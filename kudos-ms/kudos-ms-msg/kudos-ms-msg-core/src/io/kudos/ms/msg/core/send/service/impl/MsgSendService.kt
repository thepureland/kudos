package io.kudos.ms.msg.core.send.service.impl

import io.kudos.ms.msg.core.instance.dao.MsgInstanceDao
import io.kudos.ms.msg.core.send.dao.MsgSendDao
import io.kudos.ms.msg.core.send.model.po.MsgSend
import io.kudos.ms.msg.core.send.service.iservice.IMsgSendService
import io.kudos.ms.msg.core.support.security.MsgTenantOwnedCrudService
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDateTime


/**
 * Message send business service.
 *
 * @author K
 * @author AI: Codex
 * @author AI: Claude Code
 * @since 1.0.0
 */
@Service
@Transactional
open class MsgSendService(
    dao: MsgSendDao
) : MsgTenantOwnedCrudService<MsgSend, MsgSendDao>(dao), IMsgSendService {

    override fun newEntity(): MsgSend = MsgSend()

    @Autowired
    private lateinit var instanceDao: MsgInstanceDao

    /** A send may only deliver an instance of its own tenant. */
    override fun assertReferencesIn(tenantId: String, entity: MsgSend) {
        require(instanceDao.get(entity.instanceId)?.tenantId == tenantId) { "Message instance not found in this tenant" }
    }

    override fun findByIdempotencyKey(tenantId: String, idempotencyKey: String): MsgSend? =
        dao.andSearch(
            mapOf(
                MsgSend::tenantId to tenantId,
                MsgSend::idempotencyKey to idempotencyKey,
            )
        ).firstOrNull()

    override fun updateSendStatus(sendId: String, sendStatusDictCode: String): Boolean =
        dao.updateProperties(
            sendId,
            mapOf(
                MsgSend::sendStatusDictCode.name to sendStatusDictCode,
                MsgSend::updateTime.name to LocalDateTime.now(),
            )
        )

    override fun finishSend(
        sendId: String,
        successDelta: Int,
        failDelta: Int,
        finalStatusDictCode: String,
    ): Boolean {
        // Read → modify → write. Returns false if not found (was deleted).
        val current = dao.get(sendId) ?: return false
        val newSuccess = (current.successCount ?: 0) + successDelta
        val newFail = (current.failCount ?: 0) + failDelta
        return dao.updateProperties(
            sendId,
            mapOf(
                MsgSend::successCount.name to newSuccess,
                MsgSend::failCount.name to newFail,
                MsgSend::sendStatusDictCode.name to finalStatusDictCode,
                MsgSend::updateTime.name to LocalDateTime.now(),
            )
        )
    }
}
