package io.kudos.ms.auth.core.policy.service

import io.kudos.context.core.KudosContext
import io.kudos.context.core.KudosContextHolder
import io.kudos.ms.auth.common.authz.api.IAuthzDecisionApi
import io.kudos.ms.auth.common.authz.enums.PermissionEffect
import io.kudos.ms.auth.common.authz.vo.PermissionGrantVo
import io.kudos.ms.auth.common.authz.vo.SubjectRef
import io.kudos.ms.auth.core.platform.authz.PlatformAdministratorPolicy
import io.kudos.ms.auth.core.policy.TenantAdministrationGuard
import io.kudos.ms.auth.core.policy.service.impl.AuthGrantPolicyService
import io.kudos.ms.auth.core.role.dao.AuthRoleDao
import io.kudos.ms.auth.core.role.model.po.AuthRole
import io.kudos.ms.sys.common.resource.vo.SysResourceCacheEntry
import io.kudos.ms.sys.core.resource.cache.SysResourceHashCache
import io.kudos.ms.user.common.passport.vo.SessionUserPrincipal
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when` as whenCalled
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Pure-logic unit test for the operator-containment half of
 * [AuthGrantPolicyService.screenPermissionBindings]: a non-platform operator may only bind permissions
 * it already holds, so a tenant administrator cannot widen a role past its own reach (for example by
 * binding the global wildcard `*`).
 *
 * The operator's DENY grants are read from the decision point's unmerged grants, because its merged
 * code set only drops an ALLOW that a DENY covers entirely.
 *
 * Collaborators are mocked with Mockito and injected by reflection; no Spring container and no DB.
 *
 * @author K
 * @author AI: Claude Code
 * @since 1.0.0
 */
internal class AuthGrantPolicyServicePermissionBindingUnitTest {

    private val authRoleDao = mock(AuthRoleDao::class.java)
    private val tenantAdministrationGuard = mock(TenantAdministrationGuard::class.java)
    private val sysResourceHashCache = mock(SysResourceHashCache::class.java)
    private val authzDecisionApi = mock(IAuthzDecisionApi::class.java)
    private val platformAdministratorPolicy = mock(PlatformAdministratorPolicy::class.java)

    private val service = AuthGrantPolicyService().apply {
        inject("authRoleDao", authRoleDao)
        inject("tenantAdministrationGuard", tenantAdministrationGuard)
        inject("sysResourceHashCache", sysResourceHashCache)
        inject("authzDecisionApi", authzDecisionApi)
        inject("platformAdministratorPolicy", platformAdministratorPolicy)
    }

    private val roleId = "role-1"
    private val operatorId = "operator-1"
    private val platformId = "platform-1"

    @BeforeTest
    fun setUp() {
        whenCalled(authRoleDao.get(roleId)).thenReturn(
            AuthRole {
                id = roleId; tenantId = "tenant-a"; subsysCode = "ams"; active = true; builtIn = false
            },
        )
        whenCalled(authzDecisionApi.permissionCodes(SubjectRef.ofUser(operatorId), emptyMap()))
            .thenReturn(setOf("auth:role:*", "msg:template:read"))
        whenCalled(platformAdministratorPolicy.isPlatformAdministrator(platformId)).thenReturn(true)
    }

    @AfterTest
    fun cleanup() = KudosContextHolder.clear()

    @Test
    fun tenantOperatorCannotBindGlobalWildcard() {
        login(operatorId)
        val reasons = service.screenPermissionBindings(roleId, permissionCodes = listOf("*"))
        assertEquals(1, reasons.size, "binding * must be refused; actual: $reasons")
        assertTrue(reasons.first().contains("does not hold"), reasons.first())
    }

    @Test
    fun tenantOperatorCannotBindWiderWildcardThanItHolds() {
        login(operatorId)
        val reasons = service.screenPermissionBindings(roleId, permissionCodes = listOf("auth:*"))
        assertEquals(1, reasons.size, "auth:* is wider than the held auth:role:*; actual: $reasons")
    }

    @Test
    fun tenantOperatorCannotBindCodeOfAnotherModule() {
        login(operatorId)
        val reasons = service.screenPermissionBindings(roleId, permissionCodes = listOf("sys:tenant:edit"))
        assertEquals(1, reasons.size, "sys:tenant:edit is not held; actual: $reasons")
    }

    @Test
    fun tenantOperatorMayBindCodesItHolds() {
        login(operatorId)
        val reasons = service.screenPermissionBindings(
            roleId,
            permissionCodes = listOf("auth:role:*", "auth:role:read", "msg:template:read"),
        )
        assertTrue(reasons.isEmpty(), "held codes, exactly or through a wildcard, are admissible; actual: $reasons")
    }

    @Test
    fun everyUnheldCodeIsReported() {
        login(operatorId)
        val reasons = service.screenPermissionBindings(
            roleId,
            permissionCodes = listOf("*", "auth:role:read", "sys:tenant:edit"),
        )
        assertEquals(2, reasons.size, "the two unheld codes are both reported; actual: $reasons")
    }

    @Test
    fun tenantOperatorCannotBindResourceWhosePermissionItDoesNotHold() {
        login(operatorId)
        whenCalled(sysResourceHashCache.getResourcesByIds(setOf("res-sys", "res-auth"))).thenReturn(
            mapOf(
                "res-sys" to resource("res-sys", "sys:tenant:edit"),
                "res-auth" to resource("res-auth", "auth:role:read"),
            ),
        )
        val reasons = service.screenPermissionBindings(roleId, resourceIds = listOf("res-sys", "res-auth"))
        assertEquals(1, reasons.size, "only the sys resource is outside the operator's reach; actual: $reasons")
        assertTrue(reasons.first().contains("sys:tenant:edit"), reasons.first())
    }

    @Test
    fun platformAdministratorMayBindAnything() {
        login(platformId)
        val reasons = service.screenPermissionBindings(roleId, permissionCodes = listOf("*", "sys:tenant:edit"))
        assertTrue(reasons.isEmpty(), "a platform administrator is not bound by containment; actual: $reasons")
    }

    @Test
    fun trustedWorkWithoutPrincipalIsNotScreenedForContainment() {
        // Bootstrap and other trusted internal work run without a principal, as for tenant checks.
        val reasons = service.screenPermissionBindings(roleId, permissionCodes = listOf("*"))
        assertTrue(reasons.isEmpty(), "no operator means no containment to enforce; actual: $reasons")
    }

    @Test
    fun deniedCodeCannotBeBoundEvenUnderAHeldWildcard() {
        login(operatorId)
        operatorDenies("auth:role:delete")
        val reasons = service.screenPermissionBindings(
            roleId,
            permissionCodes = listOf("auth:role:delete", "auth:role:*", "auth:role:read"),
        )
        assertEquals(2, reasons.size, "the denied code and the wildcard covering it are refused; actual: $reasons")
        assertTrue(reasons.all { it.contains("is denied") }, "$reasons")
    }

    @Test
    fun denyWithWildcardInTheMiddleBlocksOverlappingCodes() {
        login(operatorId)
        operatorDenies("auth:*:delete")
        val reasons = service.screenPermissionBindings(
            roleId,
            permissionCodes = listOf("auth:role:*", "auth:role:delete", "auth:role:read"),
        )
        assertEquals(2, reasons.size, "auth:role:* and auth:role:delete overlap the DENY; actual: $reasons")
    }

    @Test
    fun denyBindingIsNotScreenedForContainment() {
        login(operatorId)
        val reasons = service.screenPermissionBindings(
            roleId,
            permissionCodes = listOf("*", "sys:tenant:edit"),
            effect = PermissionEffect.DENY,
        )
        assertTrue(reasons.isEmpty(), "a DENY only narrows, so it needs no containment; actual: $reasons")
    }

    @Test
    fun denyBindingStillRequiresACode() {
        login(operatorId)
        val reasons = service.screenPermissionBindings(roleId, permissionCodes = listOf(" "), effect = PermissionEffect.DENY)
        assertEquals(listOf("permission code must not be blank"), reasons)
    }

    @Test
    fun conditionalDenyStillBlocks() {
        login(operatorId)
        operatorHasGrants(PermissionGrantVo("auth:role:delete", PermissionEffect.DENY, condition = "time=09:00-18:00"))
        val reasons = service.screenPermissionBindings(roleId, permissionCodes = listOf("auth:role:delete"))
        assertEquals(1, reasons.size, "a DENY is honoured whatever its condition; actual: $reasons")
    }

    @Test
    fun codeHeldOnlyUnderAConditionCannotBeBoundUnconditionally() {
        login(operatorId)
        operatorHasGrants(
            PermissionGrantVo("msg:template:read", PermissionEffect.ALLOW, condition = "time=09:00-18:00"),
            PermissionGrantVo("auth:role:*", PermissionEffect.ALLOW),
        )
        val reasons = service.screenPermissionBindings(
            roleId,
            permissionCodes = listOf("msg:template:read", "auth:role:read"),
        )
        assertEquals(1, reasons.size, "only the conditionally held code is refused; actual: $reasons")
        assertTrue(reasons.first().contains("msg:template:read"), reasons.first())
    }

    @Test
    fun codeHeldBothConditionallyAndUnconditionallyIsHeld() {
        login(operatorId)
        operatorHasGrants(
            PermissionGrantVo("msg:template:read", PermissionEffect.ALLOW, condition = "time=09:00-18:00"),
            PermissionGrantVo("msg:template:read", PermissionEffect.ALLOW),
        )
        val reasons = service.screenPermissionBindings(roleId, permissionCodes = listOf("msg:template:read"))
        assertTrue(reasons.isEmpty(), "an unconditional grant of the same code still counts; actual: $reasons")
    }

    @Test
    fun denyOfAShorterCodeWithoutWildcardDoesNotOverlap() {
        login(operatorId)
        operatorDenies("auth:role")
        val reasons = service.screenPermissionBindings(roleId, permissionCodes = listOf("auth:role:*"))
        assertTrue(reasons.isEmpty(), "auth:role and auth:role:* share no concrete code; actual: $reasons")
    }

    @Test
    fun denyWithTrailingWildcardBlocksEveryCodeBelowIt() {
        login(operatorId)
        operatorDenies("auth:*")
        val reasons = service.screenPermissionBindings(roleId, permissionCodes = listOf("auth:role:*", "msg:template:read"))
        assertEquals(1, reasons.size, "auth:* overlaps auth:role:* but not msg:template:read; actual: $reasons")
    }

    private fun operatorHasGrants(vararg grants: PermissionGrantVo) {
        whenCalled(authzDecisionApi.resolveGrants(SubjectRef.ofUser(operatorId))).thenReturn(grants.toList())
    }

    private fun operatorDenies(code: String) {
        whenCalled(authzDecisionApi.resolveGrants(SubjectRef.ofUser(operatorId))).thenReturn(
            listOf(PermissionGrantVo(permissionCode = code, effect = PermissionEffect.DENY, roleId = "operator-role")),
        )
    }

    private fun resource(id: String, code: String) = SysResourceCacheEntry(
        id = id, name = id, permissionCode = code, url = null, resourceTypeDictCode = null, parentId = null,
        orderNum = null, icon = null, subSystemCode = "ams", remark = null, active = true, builtIn = false,
        createUserId = null, createUserName = null, createTime = null, updateUserId = null,
        updateUserName = null, updateTime = null,
    )

    private fun login(id: String) {
        val context = KudosContext()
        context.user = SessionUserPrincipal(id, "tenant-a", id)
        KudosContextHolder.set(context)
    }

    private fun Any.inject(field: String, value: Any) {
        val f = this::class.java.getDeclaredField(field)
        f.isAccessible = true
        f.set(this, value)
    }
}
