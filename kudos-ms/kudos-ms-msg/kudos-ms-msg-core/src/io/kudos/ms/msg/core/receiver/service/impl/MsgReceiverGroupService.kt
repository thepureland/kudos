package io.kudos.ms.msg.core.receiver.service.impl

import io.kudos.base.support.service.impl.BaseCrudService
import io.kudos.ms.msg.common.receiver.vo.MsgReceiverGroupCacheEntry
import io.kudos.ms.msg.core.receiver.dao.MsgReceiverGroupDao
import io.kudos.ms.msg.core.receiver.model.po.MsgReceiverGroup
import io.kudos.ms.msg.core.receiver.service.iservice.IMsgReceiverGroupService
import io.kudos.ms.user.core.security.UserAccessScope
import io.kudos.ms.user.core.security.UserTenantAccessGuard
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import kotlin.reflect.KClass


/**
 * Message receiver group business service.
 *
 * @author K
 * @author AI: Codex
 * @author AI: Claude Code
 * @since 1.0.0
 */
@Service
@Transactional
open class MsgReceiverGroupService(
    dao: MsgReceiverGroupDao
) : BaseCrudService<String, MsgReceiverGroup, MsgReceiverGroupDao>(dao), IMsgReceiverGroupService {

    @Transactional(readOnly = true)
    override fun <R : Any> get(id: String, returnType: KClass<R>): R? =
        if (returnType == MsgReceiverGroupCacheEntry::class) dao.get(id, returnType)
        else super.get(id, returnType)

    /**
     * Receiver groups are shared by every tenant and name the SQL table and column a group resolves
     * receivers from, so only platform administrators (and trusted internal work) may change them.
     */
    @Autowired
    protected var tenantAccess = UserTenantAccessGuard()

    private fun assertPlatformWrite() {
        require(tenantAccess.restrictedScope() == UserAccessScope.Unrestricted) {
            "Receiver groups can only be changed by a platform administrator"
        }
    }

    override fun insert(any: Any): String {
        assertPlatformWrite()
        return super.insert(any)
    }

    override fun update(any: Any): Boolean {
        assertPlatformWrite()
        return super.update(any)
    }

    override fun updateProperties(id: String, properties: Map<String, *>): Boolean {
        assertPlatformWrite()
        return super.updateProperties(id, properties)
    }

    override fun deleteById(id: String): Boolean {
        assertPlatformWrite()
        return super.deleteById(id)
    }

    override fun batchDelete(ids: Collection<String>): Int {
        assertPlatformWrite()
        return super.batchDelete(ids)
    }

    @Transactional(readOnly = true)
    override fun getReceiverGroupById(id: String): MsgReceiverGroupCacheEntry? =
        get(id, MsgReceiverGroupCacheEntry::class)

    @Transactional(readOnly = true)
    override fun listActiveReceiverGroups(receiverGroupTypeDictCode: String?): List<MsgReceiverGroupCacheEntry> =
        dao.fetchActiveReceiverGroups(receiverGroupTypeDictCode)

}
