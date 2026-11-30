package io.kudos.ms.msg.core.receiver.service.impl

import io.kudos.base.query.Criteria
import io.kudos.base.query.eq
import io.kudos.base.support.service.impl.BaseCrudService
import io.kudos.ms.msg.common.receiver.enums.MsgUnreceivedReasonEnum
import io.kudos.ms.msg.core.receiver.dao.MsgUnreceivedDao
import io.kudos.ms.msg.core.receiver.model.po.MsgUnreceived
import io.kudos.ms.msg.core.receiver.service.iservice.IMsgUnreceivedService
import io.kudos.ms.user.core.security.UserTenantAccessGuard
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDateTime


/**
 * Undelivered message business service.
 *
 * @author K
 * @author AI: Claude Code
 * @since 1.0.0
 */
@Service
@Transactional
open class MsgUnreceivedService(
    dao: MsgUnreceivedDao
) : BaseCrudService<String, MsgUnreceived, MsgUnreceivedDao>(dao), IMsgUnreceivedService {

    override fun recordFailures(
        sendId: String,
        receiverIds: Collection<String>,
        publishMethodDictCode: String,
        reason: MsgUnreceivedReasonEnum,
        tenantId: String,
    ): Int {
        if (receiverIds.isEmpty()) return 0
        val now = LocalDateTime.now()
        receiverIds.forEach { receiverId ->
            dao.insert(MsgUnreceived().apply {
                this.receiverId = receiverId
                this.sendId = sendId
                this.publishMethodDictCode = publishMethodDictCode
                this.failReason = reason.code
                this.retryCount = 0
                this.lastRetryTime = null
                this.resolved = false
                this.createTime = now
                this.updateTime = null
                this.tenantId = tenantId
            })
        }
        return receiverIds.size
    }

    /** Admin callers only see and settle their own tenant's failures; internal work is unrestricted. */
    @Autowired
    protected var tenantAccess = UserTenantAccessGuard()

    private fun assertOwned(row: MsgUnreceived) {
        val tenantId = tenantAccess.restrictedTenantId() ?: return
        require(row.tenantId == tenantId) { "Cross-tenant message administration is forbidden" }
    }

    @Transactional(readOnly = true)
    override fun findUnresolvedBySend(sendId: String): List<MsgUnreceived> {
        val criteria = Criteria(MsgUnreceived::sendId eq sendId).addAnd(MsgUnreceived::resolved eq false)
        tenantAccess.restrictedTenantId()?.let { criteria.addAnd(MsgUnreceived::tenantId eq it) }
        return dao.search(criteria)
    }

    override fun resolve(id: String): Boolean {
        if (tenantAccess.restrictedTenantId() != null) assertOwned(dao.get(id) ?: return false)
        return markResolved(id)
    }

    private fun markResolved(id: String): Boolean = dao.updateProperties(
        id,
        mapOf(
            MsgUnreceived::resolved.name to true,
            MsgUnreceived::updateTime.name to LocalDateTime.now(),
        ),
    )

    override fun bumpRetry(id: String): Boolean {
        val current = dao.get(id) ?: return false
        assertOwned(current)
        val now = LocalDateTime.now()
        return dao.updateProperties(
            id,
            mapOf(
                MsgUnreceived::retryCount.name to (current.retryCount + 1),
                MsgUnreceived::lastRetryTime.name to now,
                MsgUnreceived::updateTime.name to now,
            ),
        )
    }
}
