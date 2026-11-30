package io.kudos.ms.auth.core.role.service.impl

import io.kudos.base.support.service.impl.BaseCrudService
import io.kudos.base.bean.BeanKit
import io.kudos.base.logger.LogFactory
import io.kudos.ms.auth.common.role.vo.AuthRoleCacheEntry
import io.kudos.ms.auth.common.role.vo.request.AuthRoleQuery
import io.kudos.ms.auth.common.role.vo.response.AuthRoleRow
import io.kudos.ms.auth.common.role.vo.response.BatchBindResultVo
import io.kudos.ms.auth.common.role.vo.response.EffectivePermissionsVo
import io.kudos.ms.auth.common.role.vo.response.RoleDeleteImpactVo
import io.kudos.ms.auth.core.group.cache.AuthGroupHashCache
import io.kudos.ms.auth.core.group.dao.AuthGroupRoleDao
import io.kudos.ms.auth.core.group.event.AuthGroupRoleRelationsChanged
import io.kudos.ms.auth.core.group.service.iservice.IAuthGroupRoleService
import io.kudos.ms.auth.core.group.service.iservice.IAuthGroupUserService
import io.kudos.ms.auth.core.platform.cache.ResourceIdsByRoleIdCache
import io.kudos.ms.auth.core.platform.cache.ResourceIdsByUserIdCache
import io.kudos.ms.auth.core.policy.TenantAdministrationGuard
import io.kudos.ms.auth.core.role.cache.AuthRoleHashCache
import io.kudos.ms.auth.core.role.cache.RoleIdsByUserIdCache
import io.kudos.ms.auth.core.role.cache.UserIdsByRoleIdCache
import io.kudos.ms.auth.core.role.dao.AuthRoleDao
import io.kudos.ms.auth.core.role.dao.AuthRoleResourceDao
import io.kudos.ms.auth.core.role.dao.AuthRoleUserDao
import io.kudos.ms.auth.core.role.datascope.dao.AuthRoleScopeDao
import io.kudos.ms.auth.core.role.event.AuthRoleBatchDeleted
import io.kudos.ms.auth.core.role.event.AuthRoleDeleted
import io.kudos.ms.auth.core.role.event.AuthRoleInserted
import io.kudos.ms.auth.core.policy.iservice.IAuthGrantPolicyService
import io.kudos.ms.auth.core.role.event.AuthRoleResourceRelationsChanged
import io.kudos.ms.auth.core.role.event.AuthRoleUpdated
import io.kudos.ms.auth.core.role.event.AuthRoleUserRelationsChanged
import io.kudos.ms.auth.core.role.exclusion.dao.AuthRoleExclusionDao
import io.kudos.ms.auth.core.role.model.po.AuthRole
import io.kudos.ms.auth.core.role.service.iservice.IAuthRoleResourceService
import io.kudos.ms.auth.core.role.service.iservice.IAuthRoleService
import io.kudos.ms.auth.core.role.service.iservice.IAuthRoleUserService
import io.kudos.ms.sys.common.resource.vo.SysResourceCacheEntry
import io.kudos.ms.sys.core.resource.cache.SysResourceHashCache
import io.kudos.ms.user.common.account.support.eraseCredentials
import io.kudos.ms.user.common.account.vo.UserAccountCacheEntry
import io.kudos.ms.user.core.account.cache.UserAccountHashCache
import jakarta.annotation.Resource
import org.springframework.context.ApplicationEventPublisher
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import org.ktorm.entity.Entity
import io.kudos.ms.auth.core.organization.dao.AuthTenantRoleOverrideDao
import org.springframework.beans.factory.annotation.Autowired
import io.kudos.ms.auth.core.organization.service.OrganizationAuthorizationResolver
import io.kudos.ms.auth.core.organization.service.OrganizationRequestTargetResolver
import io.kudos.base.model.payload.ListSearchPayload
import io.kudos.base.query.PagingSearchResult
import kotlin.reflect.KClass


/**
 * Role business
 *
 * @author K
 * @author AI: Codex
 * @author AI: Cursor
 * @author AI: Claude
 * @author AI: Claude Code
 * @since 1.0.0
 */
@Service
@Transactional
open class AuthRoleService(
    dao: AuthRoleDao
) : BaseCrudService<String, AuthRole, AuthRoleDao>(dao),
    IAuthRoleService {


    @Resource
    private lateinit var userIdsByRoleIdCache: UserIdsByRoleIdCache

    @Resource
    private lateinit var resourceIdsByRoleIdCache: ResourceIdsByRoleIdCache

    @Resource
    private lateinit var userAccountHashCache: UserAccountHashCache

    @Resource
    private lateinit var sysResourceHashCache: SysResourceHashCache

    @Resource
    private lateinit var grantPolicyService: IAuthGrantPolicyService

    @Resource
    private lateinit var authRoleHashCache: AuthRoleHashCache

    @Resource
    private lateinit var roleIdsByUserIdCache: RoleIdsByUserIdCache

    @Resource
    private lateinit var resourceIdsByUserIdCache: ResourceIdsByUserIdCache

    @Resource
    private lateinit var eventPublisher: ApplicationEventPublisher

    // -- Below are injected for the aggregator methods (getEffectivePermissions, getDeleteImpact,
    //    batchBindUsers, copyRole). They cross resource boundaries (role↔group, role↔resource) on
    //    purpose; the alternative would be a separate "permissions facade" service, but the role
    //    service already mixes cross-MS concerns (e.g. sysResourceHashCache) so adding these stays
    //    in the same architectural style. None of these create a cycle: group services do not depend
    //    on the role service.

    @Resource
    private lateinit var authRoleUserDao: AuthRoleUserDao

    // -- Below are injected for the delete cascade (deleteById, batchDelete): a removed role must
    //    take its relation rows (user grants, resource grants, group bindings, custom data-scope
    //    orgs, SoD pairs) with it, otherwise the grants keep resolving from the orphan rows.

    @Resource
    private lateinit var authRoleResourceDao: AuthRoleResourceDao

    @Resource
    private lateinit var authGroupRoleDao: AuthGroupRoleDao

    @Resource
    private lateinit var authRoleScopeDao: AuthRoleScopeDao

    @Resource
    private lateinit var authRoleExclusionDao: AuthRoleExclusionDao

    @Resource
    private lateinit var authRoleUserService: IAuthRoleUserService

    @Resource
    private lateinit var authRoleResourceService: IAuthRoleResourceService

    @Resource
    private lateinit var authGroupUserService: IAuthGroupUserService

    @Resource
    private lateinit var authGroupRoleService: IAuthGroupRoleService

    @Resource
    private lateinit var authGroupHashCache: AuthGroupHashCache

    @Resource
    private lateinit var tenantAdministrationGuard: TenantAdministrationGuard

    /** Organization-mode run time: roles and resources of an organization account's current tenant. */
    @Autowired(required = false)
    private var organizationTargets: OrganizationRequestTargetResolver? = null

    @Autowired(required = false)
    private var organizationAuthorization: OrganizationAuthorizationResolver? = null

    /** The current organization authorization when it is [userId]'s own; null for everything legacy. */
    private fun organizationAuthorizationOf(userId: String) =
        organizationTargets?.forUser(userId)?.let { requireNotNull(organizationAuthorization).resolve(it) }

    /** Organization per-tenant overrides naming a deleted role go with it. */
    @Autowired(required = false)
    private var tenantRoleOverrideDao: AuthTenantRoleOverrideDao? = null

    private val log = LogFactory.getLog(this::class)

    /**
     * Organization principals read their own organization's roles only; everybody else reads exactly
     * as before.
     */
    @Transactional(readOnly = true)
    override fun get(id: String): AuthRole? {
        val organizationId = tenantAdministrationGuard.callerOrganization() ?: return super.get(id)
        return super.get(id)?.also { requireOwnRow(it.tenantId, organizationId) }
    }

    @Transactional(readOnly = true)
    override fun <R : Any> get(id: String, returnType: KClass<R>): R? {
        val organizationId = tenantAdministrationGuard.callerOrganization() ?: return super.get(id, returnType)
        val row = dao.get(id) ?: return null
        requireOwnRow(row.tenantId, organizationId)
        return super.get(id, returnType)
    }

    private fun requireOwnRow(ownerId: String, organizationId: String) =
        require(ownerId == organizationId) { "cross-organization authorization administration is forbidden." }

    @Transactional(readOnly = true)
    override fun getRoleUserIds(roleId: String): List<String> = userIdsByRoleIdCache.getUserIds(roleId)

    @Transactional(readOnly = true)
    override fun getRoleResourceIds(roleId: String): Set<String> =
        resourceIdsByRoleIdCache.getResourceIds(roleId).toSet()

    @Transactional(readOnly = true)
    override fun getRoleIds(tenantId: String): List<String> {
        tenantAdministrationGuard.assertCanManage(tenantId)
        return dao.searchActiveRoleIdsByTenantId(tenantId)
    }

    @Transactional(readOnly = true)
    override fun getRoleUsers(roleId: String): List<UserAccountCacheEntry> {
        val userIds = getRoleUserIds(roleId)
        if (userIds.isEmpty()) return emptyList()
        val usersMap = userAccountHashCache.getUsersByIds(userIds)
        // The result crosses the internal RPC boundary (see IAuthRoleService.getRoleUsers), so members
        // leave without password hashes, TOTP seed or session key; copies keep the shared cache intact.
        return userIds.mapNotNull { usersMap[it]?.eraseCredentials() }
    }

    @Transactional(readOnly = true)
    override fun getRoleResources(roleId: String): List<SysResourceCacheEntry> {
        val resourceIds = getRoleResourceIds(roleId)
        if (resourceIds.isEmpty()) return emptyList()
        val resourcesMap = sysResourceHashCache.getResourcesByIds(resourceIds)
        return resourceIds.mapNotNull { resourcesMap[it] }
    }

    @Transactional(readOnly = true)
    override fun hasResource(roleId: String, resourceId: String): Boolean =
        resourceId in getRoleResourceIds(roleId)

    @Transactional(readOnly = true)
    override fun getRoleByTenantIdAndCode(tenantId: String, roleCode: String): AuthRoleCacheEntry? =
        tenantAdministrationGuard.assertCanManage(tenantId).let {
            authRoleHashCache.getRoleByTenantIdAndRoleCode(tenantId, roleCode)?.id
        }
            ?.let { authRoleHashCache.getRoleById(it) }

    @Transactional(readOnly = true)
    override fun getRoleRecord(id: String): AuthRoleRow? = dao.get(id)?.let { role ->
        tenantAdministrationGuard.assertCanManage(role.tenantId)
        dao.getAs<AuthRoleRow>(id)
    }

    @Transactional(readOnly = true)
    override fun getRolesByTenantId(tenantId: String): List<AuthRoleRow> =
        @Suppress("UNCHECKED_CAST")
        tenantAdministrationGuard.assertCanManage(tenantId).let {
            dao.search(AuthRoleQuery(tenantId = tenantId), AuthRoleRow::class)
        }

    @Transactional(readOnly = true)
    override fun getRolesBySubsysCode(tenantId: String, subsysCode: String): List<AuthRoleRow> =
        @Suppress("UNCHECKED_CAST")
        tenantAdministrationGuard.assertCanManage(tenantId).let {
            dao.search(AuthRoleQuery(tenantId = tenantId, subsysCode = subsysCode), AuthRoleRow::class)
        }

    @Transactional
    override fun updateActive(id: String, active: Boolean): Boolean {
        val existing = dao.get(id) ?: return false
        tenantAdministrationGuard.assertCanEditRole(id, existing.tenantId)
        require(!existing.builtIn) { "built-in role $id cannot be modified." }
        val role = AuthRole.Companion {
            this.id = id
            this.active = active
        }
        val success = dao.update(role)
        if (success) {
            log.debug("Updated active status of role with id ${id} to ${active}.")
            eventPublisher.publishEvent(AuthRoleUpdated(id))
        } else {
            log.error("Failed to update active status of role with id ${id} to ${active}!")
        }
        return success
    }

    /**
     * Organization principals list their own organization's roles only (organization roles keep
     * the organization id as their owner); everybody else lists exactly as before.
     */
    @Transactional(readOnly = true)
    override fun pagingSearch(listSearchPayload: ListSearchPayload): PagingSearchResult<*> {
        val organizationId = tenantAdministrationGuard.callerOrganization() ?: return super.pagingSearch(listSearchPayload)
        require(listSearchPayload is AuthRoleQuery) { "An organization-scoped role query is required" }
        require(listSearchPayload.organizationId.isNullOrBlank() || listSearchPayload.organizationId == organizationId) {
            "cross-organization authorization administration is forbidden."
        }
        val scoped = listSearchPayload.copy(organizationId = organizationId, tenantId = organizationId).apply {
            pageNo = listSearchPayload.pageNo
            pageSize = listSearchPayload.pageSize
            orders = listSearchPayload.orders
        }
        return super.pagingSearch(scoped)
    }

    @Transactional
    override fun insert(any: Any): String {
        val owner = tenantAdministrationGuard.resolveOwner(
            BeanKit.getProperty(any, AuthRole::tenantId.name) as String?,
            BeanKit.getProperty(any, AuthRole::organizationId.name) as String?,
        )
        val code = BeanKit.getProperty(any, AuthRole::code.name) as String?
        tenantAdministrationGuard.assertRoleCodeManageable(
            requireNotNull(code) { "role code is required." },
            requireNotNull(owner.ownerId) { "role tenantId is required." },
        )
        // Organization roles carry their owner in both columns; legacy inserts go through untouched.
        val role: Any = if (owner.organizationId == null) any else Entity.create<AuthRole>().also {
            BeanKit.copyProperties(any, it)
            it.tenantId = owner.organizationId
            it.organizationId = owner.organizationId
        }
        validateParentId(role, selfId = null)
        val id = super.insert(role)
        log.debug("Added role with id ${id}.")
        eventPublisher.publishEvent(AuthRoleInserted(id))
        return id
    }

    @Transactional
    override fun update(any: Any): Boolean {
        val id = BeanKit.getProperty(any, AuthRole::id.name) as String
        val existing = dao.get(id) ?: throw IllegalArgumentException("Role not found: $id")
        tenantAdministrationGuard.assertCanEditRole(id, existing.tenantId)
        require(!existing.builtIn) { "built-in role $id cannot be modified." }
        val requestedTenant = BeanKit.getProperty(any, AuthRole::tenantId.name) as String?
        val requestedSubsys = BeanKit.getProperty(any, AuthRole::subsysCode.name) as String?
        val requestedCode = BeanKit.getProperty(any, AuthRole::code.name) as String?
        require(requestedTenant == null || requestedTenant == existing.tenantId) {
            "role tenantId is immutable (stored=${existing.tenantId}, requested=$requestedTenant)."
        }
        require(requestedSubsys == null || requestedSubsys == existing.subsysCode) {
            "role subsysCode is immutable (stored=${existing.subsysCode}, requested=$requestedSubsys)."
        }
        tenantAdministrationGuard.assertRoleCodeManageable(requestedCode ?: existing.code, existing.tenantId)
        validateParentId(any, selfId = id)
        // The generic update copies every form property, nulls included: an organization role keeps its owner columns.
        // Ownership is decided at creation: a tenant-owned row never becomes an organization row.
        val requestedOrganization = BeanKit.getProperty(any, AuthRole::organizationId.name) as String?
        require(requestedOrganization.isNullOrBlank() || requestedOrganization == existing.organizationId) {
            "organizationId is immutable (stored=${existing.organizationId}, requested=$requestedOrganization)."
        }
        val success = if (existing.organizationId == null) super.update(any) else super.update(
            Entity.create<AuthRole>().also {
                BeanKit.copyProperties(any, it)
                it.tenantId = existing.tenantId
                it.organizationId = existing.organizationId
            },
        )
        if (success) {
            log.debug("Updated role with id ${id}.")
            eventPublisher.publishEvent(AuthRoleUpdated(id))
        } else {
            log.error("Failed to update role with id ${id}!")
        }
        return success
    }

    @Transactional
    override fun deleteById(id: String): Boolean {
        val role = dao.get(id)
        if (role == null) {
            log.warn("Role with id ${id} no longer exists when attempting to delete!")
            return false
        }
        tenantAdministrationGuard.assertCanEditRole(id, role.tenantId)
        // Snapshot the affected users / resources / groups BEFORE the relation rows are removed —
        // the cache-invalidation events need them, and they are unqueryable afterwards.
        val relations = snapshotRoleRelations(id)
        val success = super.deleteById(id)
        if (success) {
            cascadeDeleteRoleRelations(id)
            log.debug("Deleted role with id ${id}.")
            eventPublisher.publishEvent(AuthRoleDeleted(id, role.tenantId, role.code))
            publishRelationCleanupEvents(id, relations)
        } else {
            log.error("Failed to delete role with id ${id}!")
        }
        return success
    }

    @Transactional
    override fun batchDelete(ids: Collection<String>): Int {
        if (ids.isEmpty()) return 0
        // Snapshot tenantId/code first; after AFTER_COMMIT the rows are deleted and downstream (tenantId, code) caches
        // can no longer query back. Ditto for the relation snapshots feeding the cleanup events.
        val roles = dao.getByIds(ids)
        roles.forEach { tenantAdministrationGuard.assertCanEditRole(it.id, it.tenantId) }
        val snapshots = roles.map { AuthRoleBatchDeleted.Item(it.id, it.tenantId, it.code) }
        val relationSnapshots = snapshots.associate { it.id to snapshotRoleRelations(it.id) }
        val count = super.batchDelete(ids)
        snapshots.forEach { cascadeDeleteRoleRelations(it.id) }
        log.debug("Batch delete roles: expected to delete ${ids.size} entries, actually deleted ${count}.")
        if (snapshots.isNotEmpty()) {
            eventPublisher.publishEvent(AuthRoleBatchDeleted(snapshots))
            relationSnapshots.forEach { (roleId, relations) -> publishRelationCleanupEvents(roleId, relations) }
        }
        return count
    }

    // -----------------------------------------------------------------------
    // Delete cascade — reclaim every grant the role carried.
    // -----------------------------------------------------------------------

    /**
     * Pre-delete snapshot of everything a role's removal invalidates: the users directly granted
     * the role (all rows, including out-of-window temporal grants), the resources it granted, and
     * the groups inheriting it. Queried before the relation rows are deleted because the
     * AFTER_COMMIT cache listeners can no longer derive these sets from the DB.
     */
    private data class RoleRelationSnapshot(
        val userIds: List<String>,
        val resourceIds: Set<String>,
        val groupIds: Set<String>,
    )

    private fun snapshotRoleRelations(roleId: String): RoleRelationSnapshot = RoleRelationSnapshot(
        userIds = authRoleUserDao.searchUserIdsByRoleId(roleId).distinct(),
        resourceIds = authRoleResourceDao.searchResourceIdsByRoleIds(listOf(roleId)),
        groupIds = authGroupRoleDao.searchGroupIdsByRoleId(roleId),
    )

    /**
     * Deletes (in the surrounding transaction) every relation row pointing at the role:
     * user grants, resource grants, group bindings, custom data-scope orgs and SoD exclusion
     * pairs. The DDL defines no FK cascade, so without this the orphan `auth_role_resource` and
     * `auth_role_user` rows would keep resolving — a deleted role's permissions would survive it.
     */
    private fun cascadeDeleteRoleRelations(roleId: String) {
        val users = authRoleUserDao.deleteByRoleId(roleId)
        val resources = authRoleResourceDao.deleteByRoleId(roleId)
        val groups = authGroupRoleDao.deleteByRoleId(roleId)
        val orgs = authRoleScopeDao.deleteAllByRoleId(roleId)
        val exclusions = authRoleExclusionDao.deleteByRoleId(roleId)
        tenantRoleOverrideDao?.deleteByRole(roleId)
        log.debug(
            "Cascade-deleted relations of role ${roleId}: ${users} user grants, ${resources} resource grants, " +
                "${groups} group bindings, ${orgs} data-scope orgs, ${exclusions} exclusion pairs."
        )
    }

    /**
     * Publishes the same relation-changed events a manual unbind of each relation would have
     * produced, so the per-user / per-role permission caches (RoleIdsByUserIdCache,
     * ResourceIdsByUserIdCache, UserIdsByRoleIdCache, ResourceIdsByRoleIdCache, ...) are
     * invalidated for everyone who held the deleted role — directly or via a group.
     */
    private fun publishRelationCleanupEvents(roleId: String, relations: RoleRelationSnapshot) {
        if (relations.userIds.isNotEmpty()) {
            eventPublisher.publishEvent(AuthRoleUserRelationsChanged(roleId, relations.userIds))
        }
        if (relations.resourceIds.isNotEmpty()) {
            eventPublisher.publishEvent(AuthRoleResourceRelationsChanged(roleId, relations.resourceIds.toList()))
        }
        // Listeners expand groupId -> userIds themselves (auth_group_user rows are untouched).
        relations.groupIds.forEach { groupId ->
            eventPublisher.publishEvent(AuthGroupRoleRelationsChanged(groupId, listOf(roleId)))
        }
    }

    @Transactional(readOnly = true)
    override fun hasRole(userId: String, roleId: String): Boolean = roleId in getUserRoleIds(userId)

    @Transactional(readOnly = true)
    override fun hasRoleByCode(userId: String, tenantId: String, roleCode: String): Boolean =
        authRoleHashCache.getRoleByTenantIdAndRoleCode(tenantId, roleCode)?.id
            ?.let { hasRole(userId, it) } == true

    @Transactional(readOnly = true)
    override fun getUserRoles(userId: String): List<AuthRoleCacheEntry> {
        val roleIds = getUserRoleIds(userId)
        if (roleIds.isEmpty()) return emptyList()
        val rolesMap = authRoleHashCache.getRolesByIds(roleIds)
        return roleIds.mapNotNull { rolesMap[it] }
    }

    @Transactional(readOnly = true)
    override fun getUserRoleIds(userId: String): List<String> =
        organizationAuthorizationOf(userId)?.let { if (it.allowed) it.roleIds.toList() else emptyList() }
            ?: roleIdsByUserIdCache.getRoleIds(userId)

    @Transactional(readOnly = true)
    override fun getUsersByRoleCode(tenantId: String, roleCode: String): List<UserAccountCacheEntry> {
        val roleId = authRoleHashCache.getRoleByTenantIdAndRoleCode(tenantId, roleCode)?.id ?: return emptyList()
        val userIds = userIdsByRoleIdCache.getUserIds(roleId)
        if (userIds.isEmpty()) return emptyList()
        return userAccountHashCache.getUsersByIds(userIds).values.toList()
    }

    @Transactional(readOnly = true)
    override fun isUserHasResource(userId: String, resourceId: String): Boolean =
        resourceId in getUserResourceIds(userId)

    @Transactional(readOnly = true)
    override fun getUserResourceIds(userId: String): Set<String> =
        organizationAuthorizationOf(userId)?.let { requireNotNull(organizationAuthorization).resourceIds(it) }
            ?: resourceIdsByUserIdCache.getResourceIds(userId).toSet()

    @Transactional(readOnly = true)
    override fun getResources(userId: String): List<SysResourceCacheEntry> {
        // Get the list of resource IDs by user ID
        val resourceIds = getUserResourceIds(userId).toList()
        if (resourceIds.isEmpty()) return emptyList()
        // Batch fetch resource cache objects (sysResourceHashCache.getResourcesByIds accepts a Set, perform a dedup conversion)
        val resourcesMap = sysResourceHashCache.getResourcesByIds(resourceIds.toSet())
        // Return resource list (in original ID order)
        return resourceIds.mapNotNull { resourcesMap[it] }
    }

    // -----------------------------------------------------------------------
    // Aggregators — replace front-end N+1 fan-outs with one-trip composite calls.
    // -----------------------------------------------------------------------

    @Transactional(propagation = Propagation.SUPPORTS, readOnly = true)
    override fun getEffectivePermissions(userId: String): EffectivePermissionsVo {
        // Direct role IDs: bypass IAuthRoleUserService.getRoleIdsByUserId because that's actually
        // the cached *effective* set (it includes group-inherited roles). The dao gives the bare
        // role_user table — which is what "direct" means.
        val directRoleIds: List<String> = authRoleUserDao.searchRoleIdsByUserId(userId)
        val groupIds: Set<String> = authGroupUserService.getGroupIdsByUserId(userId)

        if (directRoleIds.isEmpty() && groupIds.isEmpty()) return EffectivePermissionsVo.empty()

        // groupId -> role IDs inherited via that group (deduplicated by Set on the read side).
        val roleIdsByGroup: Map<String, Set<String>> = groupIds.associateWith { gid ->
            authGroupRoleService.getRoleIdsByGroupId(gid)
        }

        // Resolve all role metadata once (direct + inherited, dedup), then partition.
        val allRoleIds: Set<String> = (directRoleIds.asSequence() + roleIdsByGroup.values.asSequence().flatten()).toSet()
        val rolesMap: Map<String, AuthRoleCacheEntry> =
            if (allRoleIds.isEmpty()) emptyMap() else authRoleHashCache.getRolesByIds(allRoleIds)

        val directRoles: List<AuthRoleCacheEntry> = directRoleIds.mapNotNull { rolesMap[it] }
        val groupsList: List<AuthGroupCacheEntryAlias> =
            if (groupIds.isEmpty()) emptyList() else authGroupHashCache.getGroupsByIds(groupIds).values.toList()
        val rolesByGroup: Map<String, List<AuthRoleCacheEntry>> =
            roleIdsByGroup.mapValues { (_, rids) -> rids.mapNotNull { rolesMap[it] } }

        // Resources per role: one cache hit per role for the id list, one batch lookup for metadata.
        // Empty roles are pruned so the JSON doesn't carry useless `roleId: []` pairs.
        val resourcesByRole: Map<String, List<SysResourceCacheEntry>> = allRoleIds.associateWith { rid ->
            val resIds = resourceIdsByRoleIdCache.getResourceIds(rid)
            if (resIds.isEmpty()) emptyList() else {
                val map = sysResourceHashCache.getResourcesByIds(resIds.toSet())
                resIds.mapNotNull { map[it] }
            }
        }.filterValues { it.isNotEmpty() }

        return EffectivePermissionsVo(
            directRoles = directRoles,
            groups = groupsList,
            rolesByGroup = rolesByGroup,
            resourcesByRole = resourcesByRole,
        )
    }

    @Transactional(propagation = Propagation.SUPPORTS, readOnly = true)
    override fun getRoleNamesByResourceIds(resourceIds: Collection<String>): Map<String, List<String>> {
        if (resourceIds.isEmpty()) return emptyMap()
        // resourceId -> role ids granted that resource (one cache hit per resource).
        val roleIdsByResource: Map<String, Set<String>> = resourceIds.toSet().associateWith { resId ->
            authRoleResourceService.getRoleIdsByResourceId(resId)
        }
        // Resolve every referenced role's metadata once, then map ids -> names.
        val allRoleIds: Set<String> = roleIdsByResource.values.asSequence().flatten().toSet()
        val rolesMap: Map<String, AuthRoleCacheEntry> =
            if (allRoleIds.isEmpty()) emptyMap() else authRoleHashCache.getRolesByIds(allRoleIds)
        return roleIdsByResource
            .mapValues { (_, rids) -> rids.mapNotNull { rolesMap[it]?.name }.distinct().sorted() }
            .filterValues { it.isNotEmpty() }
    }

    @Transactional(propagation = Propagation.SUPPORTS, readOnly = true)
    override fun getDeleteImpact(roleIds: Collection<String>): RoleDeleteImpactVo {
        if (roleIds.isEmpty()) return RoleDeleteImpactVo.zero()
        // Union over all roles. Sets de-duplicate so a user/group bound to multiple roles in the
        // batch counts once — matches the UI's "this batch's blast radius" phrasing.
        val allUserIds = HashSet<String>()
        val allGroupIds = HashSet<String>()
        for (rid in roleIds) {
            allUserIds.addAll(authRoleUserService.getUserIdsByRoleId(rid))
            allGroupIds.addAll(authGroupRoleService.getGroupIdsByRoleId(rid))
        }
        return RoleDeleteImpactVo(users = allUserIds.size, groups = allGroupIds.size)
    }

    @Transactional
    override fun batchBindUsers(roleIds: Collection<String>, userIds: Collection<String>): BatchBindResultVo {
        if (roleIds.isEmpty() || userIds.isEmpty()) return BatchBindResultVo.empty()
        var ok = 0
        val failures = mutableListOf<BatchBindResultVo.BatchBindFailure>()
        // Per-role transaction boundary: each batchBind is its own commit so a bad row doesn't
        // strand the rest. The admin UI displays partial-failure detail; cross-role atomicity
        // isn't worth the multi-row write lock.
        for (rid in roleIds) {
            try {
                authRoleUserService.batchBind(rid, userIds)
                ok++
            } catch (e: Exception) {
                log.warn("Batch-bind failed for role ${rid}: ${e.message}")
                failures += BatchBindResultVo.BatchBindFailure(ownerId = rid, reason = e.message ?: e.javaClass.simpleName)
            }
        }
        return BatchBindResultVo(ok = ok, failures = failures)
    }

    @Transactional
    override fun copyRole(sourceId: String, code: String, name: String, copyResources: Boolean): String {
        require(code.isNotBlank()) { "Target role code must not be blank" }
        require(name.isNotBlank()) { "Target role name must not be blank" }
        val source = authRoleHashCache.getRoleById(sourceId)
            ?: throw IllegalArgumentException("Source role not found: $sourceId")
        val sourceTenant = source.tenantId
            ?: throw IllegalArgumentException("Source role $sourceId has no tenant.")
        tenantAdministrationGuard.assertRoleCodeManageable(code, sourceTenant)

        // Build the new PO from the source's audit-neutral fields. Audit columns (createUserId
        // etc.) are left null so BaseCrudService's audit interceptor stamps the current operator.
        val newRole = AuthRole.Companion {
            this.code = code
            this.name = name
            // Required non-null fields on the PO; the cache entry's tenantId / subsysCode are
            // nullable so we fall back to empty-string when (somehow) absent rather than NPE.
            this.tenantId = sourceTenant
            this.subsysCode = source.subsysCode ?: ""
            this.remark = source.remark
            this.active = source.active ?: true
            this.builtIn = false  // copies are never built-in regardless of source
        }
        val newId: String = dao.insert(newRole)
        log.debug("Copied role ${sourceId} -> ${newId} (copyResources=${copyResources})")
        eventPublisher.publishEvent(AuthRoleInserted(newId))

        if (copyResources) {
            val resourceIds = authRoleResourceService.getResourceIdsByRoleId(sourceId)
            if (resourceIds.isNotEmpty()) {
                authRoleResourceService.batchBind(newId, resourceIds)
                log.debug("Copied ${resourceIds.size} resource grants from role ${sourceId} to ${newId}.")
            }
        }
        return newId
    }

    // -----------------------------------------------------------------------
    // Role inheritance (parent_id) — validation + ancestor walk.
    // -----------------------------------------------------------------------

    @Transactional(propagation = Propagation.SUPPORTS, readOnly = true)
    override fun getAncestorRoleIds(roleId: String): List<String> {
        // Walk the parent chain, nearest ancestor first. Depth-capped and visited-tracked so a
        // malformed cycle (forbidden at write time, but defended here too) can never spin.
        val result = ArrayList<String>()
        val seen = HashSet<String>().apply { add(roleId) }
        var current = dao.get(roleId)?.parentId?.takeIf { it.isNotBlank() }
        var depth = 0
        while (current != null && depth < MAX_PARENT_WALK_DEPTH) {
            if (!seen.add(current)) break // converged or cycle
            result.add(current)
            current = dao.get(current)?.parentId?.takeIf { it.isNotBlank() }
            depth++
        }
        return result
    }

    /**
     * Validate a role's parent_id before insert/update. A null/blank parent means "root role" and is
     * always valid. Otherwise the parent must:
     *  - not be the role itself (a role cannot be its own parent);
     *  - reference an existing role;
     *  - live in the same tenant and the same subsystem (inheritance never crosses those boundaries);
     *  - not be the role's own descendant (which would close a cycle).
     *
     * @param any the create/update form being persisted
     * @param selfId the id of the role being updated, or null on insert
     */
    private fun validateParentId(any: Any, selfId: String?) {
        val parentId = (BeanKit.getProperty(any, AuthRole::parentId.name) as String?)
            ?.takeIf { it.isNotBlank() }
            ?: return // root role — nothing to validate

        // A role cannot be its own parent.
        require(selfId == null || parentId != selfId) {
            "A role cannot be its own parent (id=${selfId})."
        }

        // The parent must exist.
        val parent = dao.get(parentId)
            ?: throw IllegalArgumentException("Parent role not found: ${parentId}")

        // Resolve the effective tenant / subsystem of the role being persisted. On update the form
        // may omit them (partial update), in which case the stored values are preserved — fall back
        // to the existing row so the comparison is against what will actually be persisted.
        val existing = selfId?.let { dao.get(it) }
        val tenantId = (BeanKit.getProperty(any, AuthRole::tenantId.name) as String?) ?: existing?.tenantId
        val subsysCode = (BeanKit.getProperty(any, AuthRole::subsysCode.name) as String?) ?: existing?.subsysCode

        require(parent.tenantId == tenantId) {
            "Parent role ${parentId} belongs to a different tenant (parent=${parent.tenantId}, role=${tenantId})."
        }
        require(parent.subsysCode == subsysCode) {
            "Parent role ${parentId} belongs to a different subsystem (parent=${parent.subsysCode}, role=${subsysCode})."
        }

        // Cycle prevention (update only — a brand-new role has no descendants yet). The chosen parent
        // must be neither a descendant of the role, nor have the role already among its ancestors.
        if (selfId != null) {
            val descendants = dao.searchDescendantRoleIds(selfId)
            require(parentId !in descendants) {
                "Parent role ${parentId} is a descendant of role ${selfId}; assigning it would create a cycle."
            }
            val parentAncestors = dao.searchAncestorRoleIds(setOf(parentId))
            require(selfId !in parentAncestors) {
                "Role ${selfId} is already an ancestor of parent ${parentId}; assigning it would create a cycle."
            }

            // Structural validity is not admissibility. Re-parenting silently rewrites the effective
            // permissions of every holder of this role and of its descendants, so it can introduce a
            // separation-of-duties breach that no bind-time check would ever catch — SoD is evaluated
            // when a grant is written, and this writes no grant.
            grantPolicyService.assertNoRejection(grantPolicyService.screenReparent(selfId, parentId))
        }
    }

    companion object {
        /** Safety cap on the parent-chain walk; cycles are forbidden at write time but defended here too. */
        private const val MAX_PARENT_WALK_DEPTH = 64
    }

}

/** Local alias so the type appears in the import block above for clarity. */
private typealias AuthGroupCacheEntryAlias = io.kudos.ms.auth.common.group.vo.AuthGroupCacheEntry
