package io.kudos.ms.msg.core.support.security

import io.kudos.base.model.payload.ListSearchPayload
import io.kudos.base.query.enums.OperatorEnum
import io.kudos.context.core.KudosContext
import io.kudos.context.core.KudosContextHolder
import io.kudos.ms.msg.core.instance.dao.MsgInstanceDao
import io.kudos.ms.msg.core.instance.model.po.MsgInstance
import io.kudos.ms.msg.core.instance.service.impl.MsgInstanceService
import io.kudos.ms.msg.core.receiver.dao.MsgReceiveDao
import io.kudos.ms.msg.core.receiver.dao.MsgReceiverGroupDao
import io.kudos.ms.msg.core.receiver.dao.MsgUnreceivedDao
import io.kudos.ms.msg.core.receiver.model.po.MsgReceive
import io.kudos.ms.msg.core.receiver.model.po.MsgUnreceived
import io.kudos.ms.msg.core.receiver.service.impl.MsgReceiveService
import io.kudos.ms.msg.core.receiver.service.impl.MsgReceiverGroupService
import io.kudos.ms.msg.core.receiver.service.impl.MsgUnreceivedService
import io.kudos.ms.msg.core.send.dao.MsgSendDao
import io.kudos.ms.msg.core.send.model.po.MsgSend
import io.kudos.ms.msg.core.template.dao.MsgTemplateDao
import io.kudos.ms.msg.core.template.model.po.MsgTemplate
import io.kudos.ms.msg.core.template.service.impl.MsgTemplateService
import io.kudos.ms.user.common.passport.vo.SessionUserPrincipal
import io.kudos.ms.user.common.security.IPlatformAdministratorPolicy
import io.kudos.ms.user.core.account.dao.UserAccountDao
import io.kudos.ms.user.core.account.model.po.UserAccount
import io.kudos.ms.user.core.security.UserTenantAccessGuard
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers
import org.mockito.Mockito.`when` as whenCalled
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Pure unit test that the message admin services keep a tenant administrator inside its own tenant:
 * the tenant of a create comes from the caller, foreign rows can be neither read, changed nor deleted,
 * listings are always narrowed to the caller's tenant, cross-tenant references are refused, and
 * receiver groups (shared by all tenants) are writable by platform administrators only. Trusted
 * internal work without a principal is unaffected.
 *
 * @author AI: Claude Code
 * @since 1.0.0
 */
internal class MsgTenantIsolationUnitTest {

    private val templateDao = mock(MsgTemplateDao::class.java)
    private val templates = MsgTemplateService(templateDao)

    @AfterTest
    fun signOut() = KudosContextHolder.clear()

    private fun signIn(tenantId: String = "tenant-a") {
        KudosContextHolder.set(KudosContext().apply { user = SessionUserPrincipal("admin-a", tenantId, "admin-a") })
    }

    private fun template(id: String, tenantId: String) = MsgTemplate {
        this.id = id
        this.tenantId = tenantId
        eventTypeDictCode = "evt"
        msgTypeDictCode = "email"
        defaultActive = true
    }

    /** A create/update body as a client sends it: the tenant is whatever the client chose. */
    data class TemplateForm(
        val id: String? = null,
        val eventTypeDictCode: String = "evt",
        val msgTypeDictCode: String = "email",
        val title: String? = "hello",
        val tenantId: String? = null,
    )

    private fun anyEntity(): MsgTemplate = ArgumentMatchers.any(MsgTemplate::class.java) ?: template("x", "x")

    @Test
    fun createTakesTheCallersTenantAndRefusesAForeignOne() {
        signIn()
        whenCalled(templateDao.insert(anyEntity())).thenReturn("new")
        assertEquals("new", templates.insert(TemplateForm()))
        val captor = ArgumentCaptor.forClass(MsgTemplate::class.java)
        verify(templateDao).insert(captor.capture() ?: template("x", "x"))
        assertEquals("tenant-a", captor.value.tenantId)
        assertEquals("hello", captor.value.title)

        assertFailsWith<IllegalArgumentException> { templates.insert(TemplateForm(tenantId = "tenant-b")) }
    }

    @Test
    fun foreignRowsCanBeNeitherReadNorChangedNorDeleted() {
        whenCalled(templateDao.get("b-1")).thenReturn(template("b-1", "tenant-b"))
        whenCalled(templateDao.get("a-1")).thenReturn(template("a-1", "tenant-a"))
        signIn()
        assertFailsWith<IllegalArgumentException> { templates.get("b-1") }
        assertFailsWith<IllegalArgumentException> { templates.update(TemplateForm(id = "b-1")) }
        assertFailsWith<IllegalArgumentException> { templates.deleteById("b-1") }
        assertNotNull(templates.get("a-1"))
        assertFailsWith<IllegalArgumentException> { templates.update(TemplateForm(id = "a-1", tenantId = "tenant-b")) }
        verify(templateDao, never()).update(anyEntity())
        verify(templateDao, never()).deleteById("b-1")
    }

    @Test
    fun aMixedBatchDeletesNothing() {
        whenCalled(templateDao.getByIds(listOf("a-1", "b-1"))).thenReturn(
            listOf(template("a-1", "tenant-a"), template("b-1", "tenant-b")),
        )
        signIn()
        assertFailsWith<IllegalArgumentException> { templates.batchDelete(listOf("a-1", "b-1")) }
        verify(templateDao, never()).batchDelete(listOf("a-1", "b-1"))
    }

    @Test
    fun listingsAreAlwaysNarrowedToTheCallersTenant() {
        signIn()
        val query = io.kudos.ms.msg.common.template.vo.request.MsgTemplateQuery(eventTypeDictCode = "evt")
        templates.pagingSearch(query)
        val captor = ArgumentCaptor.forClass(ListSearchPayload::class.java)
        verify(templateDao).search(captor.capture() ?: query)
        val criteria = captor.value.getCriterions().orEmpty()
        assertTrue(
            criteria.any { it.property == "tenantId" && it.operator == OperatorEnum.EQ && it.value == "tenant-a" },
            "tenant criterion missing: $criteria",
        )
        assertTrue(criteria.any { it.property == "eventTypeDictCode" && it.value == "evt" }, "$criteria")

        val foreign = io.kudos.ms.msg.common.template.vo.request.MsgTemplateQuery(tenantId = "tenant-b")
        assertFailsWith<IllegalArgumentException> { templates.pagingSearch(foreign) }
    }

    @Test
    fun trustedInternalWorkIsUnrestricted() {
        whenCalled(templateDao.get("b-1")).thenReturn(template("b-1", "tenant-b"))
        whenCalled(templateDao.insert(TemplateForm(tenantId = "tenant-b"))).thenReturn("new")
        assertNotNull(templates.get("b-1"))
        assertEquals("new", templates.insert(TemplateForm(tenantId = "tenant-b")))
    }

    @Test
    fun anInstanceCannotUseAnotherTenantsTemplate() {
        val instanceDao = mock(MsgInstanceDao::class.java)
        val instances = MsgInstanceService(instanceDao).apply { inject("templateDao", templateDao) }
        whenCalled(templateDao.get("b-1")).thenReturn(template("b-1", "tenant-b"))
        signIn()
        assertFailsWith<IllegalArgumentException> { instances.insert(InstanceForm(templateId = "b-1")) }
        verify(instanceDao, never()).insert(ArgumentMatchers.any(MsgInstance::class.java) ?: MsgInstance())
    }

    data class InstanceForm(val templateId: String? = null, val tenantId: String? = null)

    @Test
    fun unreceivedFailuresOfAnotherTenantCannotBeSettled() {
        val dao = mock(MsgUnreceivedDao::class.java)
        val service = MsgUnreceivedService(dao)
        whenCalled(dao.get("u-b")).thenReturn(MsgUnreceived().apply { id = "u-b"; tenantId = "tenant-b"; retryCount = 0 })
        signIn()
        assertFailsWith<IllegalArgumentException> { service.resolve("u-b") }
        assertFailsWith<IllegalArgumentException> { service.bumpRetry("u-b") }
        verify(dao, never()).updateProperties(ArgumentMatchers.eq("u-b") ?: "u-b", ArgumentMatchers.anyMap<String, Any?>() ?: emptyMap<String, Any?>())
    }

    @Test
    fun receiverGroupsAreWritableByPlatformAdministratorsOnly() {
        val dao = mock(MsgReceiverGroupDao::class.java)
        val service = MsgReceiverGroupService(dao)
        signIn()
        assertFailsWith<IllegalArgumentException> { service.insert(mapOf("code" to "all")) }
        assertFailsWith<IllegalArgumentException> { service.deleteById("g-1") }
        assertFailsWith<IllegalArgumentException> { service.batchDelete(listOf("g-1")) }
        assertFailsWith<IllegalArgumentException> { service.updateProperties("g-1", mapOf("active" to false)) }
        verify(dao, never()).deleteById("g-1")
    }

    // ---- the restricted paths that succeed ----

    @Test
    fun anUpdateOfAnOwnRowKeepsStoredColumnsAndTheCallersTenant() {
        whenCalled(templateDao.get("a-1")).thenReturn(template("a-1", "tenant-a"))
        whenCalled(templateDao.update(anyEntity())).thenReturn(true)
        signIn()
        assertTrue(templates.update(TemplateForm(id = "a-1", title = "changed")))
        val captor = ArgumentCaptor.forClass(MsgTemplate::class.java)
        verify(templateDao).update(captor.capture() ?: template("x", "x"))
        assertEquals("a-1", captor.value.id)
        assertEquals("changed", captor.value.title)
        assertEquals("evt", captor.value.eventTypeDictCode)
        assertEquals("tenant-a", captor.value.tenantId)
    }

    @Test
    fun anEntityBuiltInProcessIsStampedInPlaceRatherThanCopied() {
        // Publishing inserts entities it built itself; with a principal on the thread they must not be copied.
        whenCalled(templateDao.insert(anyEntity())).thenReturn("new")
        val built = MsgTemplate {
            eventTypeDictCode = "evt"
            msgTypeDictCode = "email"
            defaultActive = true
        }
        signIn()
        assertEquals("new", templates.insert(built))
        val captor = ArgumentCaptor.forClass(MsgTemplate::class.java)
        verify(templateDao).insert(captor.capture() ?: built)
        assertSame(built, captor.value)
        assertEquals("tenant-a", built.tenantId)
    }

    @Test
    fun aPagedListingIsCountedWithinTheCallersTenant() {
        signIn()
        val query = io.kudos.ms.msg.common.template.vo.request.MsgTemplateQuery().apply { pageNo = 1 }
        templates.pagingSearch(query)
        val captor = ArgumentCaptor.forClass(io.kudos.base.model.payload.ISearchPayload::class.java)
        verify(templateDao).count(captor.capture() ?: query)
        val criteria = (captor.value as ListSearchPayload).getCriterions().orEmpty()
        assertTrue(criteria.any { it.property == "tenantId" && it.value == "tenant-a" }, "$criteria")
    }

    @Test
    fun aPlatformAdministratorIsNotConfinedToItsTenant() {
        val guard = UserTenantAccessGuard().apply {
            inject("platformAdministratorPolicies", listOf(IPlatformAdministratorPolicy { it == "admin-a" }))
        }
        templates.inject("tenantAccess", guard, MsgTenantOwnedCrudService::class.java)
        whenCalled(templateDao.get("b-1")).thenReturn(template("b-1", "tenant-b"))
        signIn()
        assertNotNull(templates.get("b-1"))
    }

    @Test
    fun ownTenantFailuresCanBeListedAndSettled() {
        val dao = mock(MsgUnreceivedDao::class.java)
        val service = MsgUnreceivedService(dao)
        whenCalled(dao.get("u-a")).thenReturn(MsgUnreceived().apply { id = "u-a"; tenantId = "tenant-a"; retryCount = 0 })
        whenCalled(dao.updateProperties(ArgumentMatchers.anyString() ?: "", ArgumentMatchers.anyMap<String, Any?>() ?: emptyMap<String, Any?>())).thenReturn(true)
        signIn()
        assertTrue(service.resolve("u-a"))
        assertTrue(service.bumpRetry("u-a"))
        service.findUnresolvedBySend("s-1")
        val captor = ArgumentCaptor.forClass(io.kudos.base.query.Criteria::class.java)
        verify(dao).search(captor.capture() ?: io.kudos.base.query.Criteria())
        assertTrue(captor.value.toString().contains("tenant-a"), "tenant filter missing: ${captor.value}")
    }

    // ---- receipts ----

    data class ReceiveForm(val sendId: String, val receiverId: String, val tenantId: String? = null)

    @Test
    fun aReceiptCannotLandInAnotherTenantsInbox() {
        val receiveDao = mock(MsgReceiveDao::class.java)
        val sendDao = mock(MsgSendDao::class.java)
        val accountDao = mock(UserAccountDao::class.java)
        val receives = MsgReceiveService(receiveDao).apply {
            inject("sendDao", sendDao)
            inject("userAccountDao", accountDao)
        }
        whenCalled(sendDao.get("s-a")).thenReturn(MsgSend { id = "s-a"; tenantId = "tenant-a"; instanceId = "i-a" })
        whenCalled(accountDao.get("u-a")).thenReturn(UserAccount { id = "u-a"; tenantId = "tenant-a" })
        whenCalled(accountDao.get("u-b")).thenReturn(UserAccount { id = "u-b"; tenantId = "tenant-b" })
        whenCalled(receiveDao.insert(ArgumentMatchers.any(MsgReceive::class.java) ?: MsgReceive())).thenReturn("r-1")
        signIn()
        assertFailsWith<IllegalArgumentException> { receives.insert(ReceiveForm("s-a", "u-b")) }
        assertEquals("r-1", receives.insert(ReceiveForm("s-a", "u-a")))
    }

    private fun Any.inject(field: String, value: Any, owner: Class<*> = this::class.java) {
        val f = owner.getDeclaredField(field)
        f.isAccessible = true
        f.set(this, value)
    }
}
