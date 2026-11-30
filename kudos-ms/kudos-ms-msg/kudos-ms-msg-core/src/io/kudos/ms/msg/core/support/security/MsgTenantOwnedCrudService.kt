package io.kudos.ms.msg.core.support.security

import io.kudos.ability.data.rdb.ktorm.support.IDbEntity
import io.kudos.base.bean.BeanKit
import io.kudos.base.model.contract.entity.IIdEntity
import io.kudos.base.model.payload.ListSearchPayload
import io.kudos.base.model.payload.MutableListSearchPayload
import io.kudos.base.query.Criterion
import io.kudos.base.query.PagingSearchResult
import io.kudos.base.query.enums.OperatorEnum
import io.kudos.base.support.dao.IBaseCrudDao
import io.kudos.base.support.logic.AndOrEnum
import io.kudos.base.support.service.impl.BaseCrudService
import io.kudos.ms.user.core.security.UserTenantAccessGuard
import org.springframework.beans.factory.annotation.Autowired
import kotlin.reflect.KClass
import kotlin.reflect.full.declaredMemberProperties

/**
 * Keeps the generic CRUD of a tenant-owned message table inside the caller's tenant.
 *
 * The admin controllers hand request bodies and ids straight to the service, and the bodies carry a
 * `tenantId` the client chose. A tenant administrator could therefore create rows in another tenant,
 * read, change or delete another tenant's rows by id, and list every tenant's rows by leaving the
 * tenant filter out. Here the tenant comes from the caller, never from the request:
 *
 * - **insert:** a supplied `tenantId` must be the caller's; an omitted one is filled with it.
 * - **update:** the stored row must be the caller's, and the tenant cannot be changed.
 * - **get / delete / batchDelete:** the stored rows must be the caller's (a batch is checked whole
 *   before anything is deleted).
 * - **pagingSearch:** a supplied tenant filter must be the caller's; the caller's tenant is always
 *   added, before paging and counting.
 *
 * Callers without a principal (trusted internal work: publishing, listeners) and platform
 * administrators are not restricted. Organization principals are refused: message administration is
 * per tenant and organization management grants no message permissions.
 *
 * @author AI: Claude Code
 * @since 1.0.0
 */
abstract class MsgTenantOwnedCrudService<E : IIdEntity<String>, DAO : IBaseCrudDao<String, E>>(dao: DAO) :
    BaseCrudService<String, E, DAO>(dao) {

    @Autowired
    protected var tenantAccess = UserTenantAccessGuard()

    /** A fresh persistent entity, used to apply the caller's tenant to a create request. */
    protected abstract fun newEntity(): E

    /**
     * Rows this entity points at that must sit in the same tenant (a template, an instance, a send).
     * Called with the caller's tenant for restricted callers only.
     */
    protected open fun assertReferencesIn(tenantId: String, entity: E) = Unit

    /** The caller's tenant, or null for trusted internal work and platform administrators. */
    protected fun restrictedTenantId(): String? = tenantAccess.restrictedTenantId()

    /** Fails unless [stored] belongs to the caller's tenant; a no-op for unrestricted callers. */
    protected fun assertOwned(stored: Any) {
        val tenantId = restrictedTenantId() ?: return
        require(tenantOf(stored) == tenantId) { "Cross-tenant message administration is forbidden" }
    }

    override fun get(id: String): E? = dao.get(id)?.also(::assertOwned)

    override fun <R : Any> get(id: String, returnType: KClass<R>): R? {
        if (restrictedTenantId() != null) get(id) ?: return null
        return super.get(id, returnType)
    }

    override fun insert(any: Any): String {
        val tenantId = restrictedTenantId() ?: return super.insert(any)
        tenantOf(any)?.takeIf(String::isNotBlank)?.let {
            require(it == tenantId) { "Cross-tenant message administration is forbidden" }
        }
        // An entity built in-process is stamped in place; only request VOs are copied into a fresh one
        // (copying an entity would read its unset id through Ktorm's default-value fallback).
        @Suppress("UNCHECKED_CAST")
        val entity = if (any is IDbEntity<*, *>) any as E else newEntity().also { BeanKit.copyProperties(any, it) }
        BeanKit.setProperty(entity, TENANT_ID, tenantId)
        assertReferencesIn(tenantId, entity)
        return super.insert(entity)
    }

    override fun update(any: Any): Boolean {
        val tenantId = restrictedTenantId() ?: return super.update(any)
        val id = requireNotNull(BeanKit.getProperty(any, "id") as? String) { "id is required" }
        val stored = get(id) ?: return false
        tenantOf(any)?.takeIf(String::isNotBlank)?.let {
            require(it == tenantId) { "Message tenant cannot be changed" }
        }
        val entity = newEntity()
        BeanKit.copyProperties(stored, entity)
        BeanKit.copyProperties(any, entity)
        BeanKit.setProperty(entity, TENANT_ID, tenantId)
        assertReferencesIn(tenantId, entity)
        return super.update(entity)
    }

    override fun deleteById(id: String): Boolean {
        if (restrictedTenantId() != null) get(id) ?: return false
        return super.deleteById(id)
    }

    override fun batchDelete(ids: Collection<String>): Int {
        if (restrictedTenantId() != null) dao.getByIds(ids).forEach(::assertOwned)
        return super.batchDelete(ids)
    }

    override fun pagingSearch(listSearchPayload: ListSearchPayload): PagingSearchResult<*> {
        val requested = tenantOf(listSearchPayload)?.takeIf(String::isNotBlank)
        val tenantId = tenantAccess.queryTenantId(requested)
        if (restrictedTenantId() == null) return super.pagingSearch(listSearchPayload)
        // The admin query DTOs are conjunctions; refuse any other shape rather than OR the tenant away.
        require(listSearchPayload.getAndOr() == AndOrEnum.AND) { "Tenant queries must use conjunctions" }
        val operators = listSearchPayload.getOperators().orEmpty().mapKeys { it.key.name }
        val conditions = listSearchPayload.getCriterions() ?: listSearchPayload::class.declaredMemberProperties
            .filter { it.name != TENANT_ID }
            .mapNotNull { p ->
                val value = p.getter.call(listSearchPayload)
                val operator = operators[p.name] ?: OperatorEnum.EQ
                if (value == null && p.name !in listSearchPayload.getNullProperties().orEmpty()) null
                else Criterion(p.name, if (value == null) OperatorEnum.IS_NULL else operator, value)
            }
        val scoped = MutableListSearchPayload().apply {
            pageNo = listSearchPayload.pageNo
            pageSize = listSearchPayload.pageSize?.coerceAtMost(listSearchPayload.getMaxPageSize())
            orders = listSearchPayload.orders
            setReturnEntityClass(listSearchPayload.getReturnEntityClass())
            setReturnProperties(listSearchPayload.getReturnProperties())
            setCriterions(conditions + Criterion(TENANT_ID, OperatorEnum.EQ, tenantId, alias = "authorizedTenant"))
        }
        return super.pagingSearch(scoped)
    }

    private fun tenantOf(value: Any): String? =
        runCatching { BeanKit.getProperty(value, TENANT_ID) as? String }.getOrNull()

    private companion object {
        const val TENANT_ID = "tenantId"
    }
}
