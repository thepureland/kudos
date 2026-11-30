package io.kudos.ms.msg.core.receiver.service.impl

import io.kudos.base.query.Criteria
import io.kudos.base.query.eq
import io.kudos.base.query.inList
import io.kudos.base.query.sort.Order
import io.kudos.ms.msg.common.receiver.enums.MsgReceiveStatusEnum
import io.kudos.ms.msg.common.receiver.vo.MsgReceiveCacheEntry
import io.kudos.ms.msg.core.receiver.dao.MsgReceiveDao
import io.kudos.ms.msg.core.receiver.model.po.MsgReceive
import io.kudos.ms.msg.core.receiver.service.iservice.IMsgReceiveService
import io.kudos.ms.msg.core.send.dao.MsgSendDao
import io.kudos.ms.msg.core.support.security.MsgTenantOwnedCrudService
import io.kudos.ms.user.core.account.dao.UserAccountDao
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDateTime


/**
 * Message receive business service.
 *
 * @author K
 * @author AI: Codex
 * @author AI: Claude Code
 * @since 1.0.0
 */
@Service
@Transactional
open class MsgReceiveService(
    dao: MsgReceiveDao
) : MsgTenantOwnedCrudService<MsgReceive, MsgReceiveDao>(dao), IMsgReceiveService {

    override fun newEntity(): MsgReceive = MsgReceive()

    @Autowired
    private lateinit var sendDao: MsgSendDao

    @Autowired
    private lateinit var userAccountDao: UserAccountDao

    /**
     * A receipt may only belong to a send of its own tenant, and land in the inbox of an account that
     * serves that tenant: inbox reads go by receiver alone, so a foreign receiver would see this tenant's
     * message.
     */
    override fun assertReferencesIn(tenantId: String, entity: MsgReceive) {
        require(sendDao.get(entity.sendId)?.tenantId == tenantId) { "Message send not found in this tenant" }
        val receiver = userAccountDao.get(entity.receiverId)
        require(receiver != null && tenantAccess.accountServesTenant(receiver.tenantId, receiver.organizationId, tenantId)) {
            "Message receiver not found in this tenant"
        }
    }

    @Transactional(readOnly = true)
    override fun getReceivesByUserId(receiverId: String): List<MsgReceiveCacheEntry> =
        dao.searchAs<MsgReceiveCacheEntry>(
            Criteria(MsgReceive::receiverId eq receiverId),
            Order.desc(MsgReceive::createTime.name),
        )

    @Transactional(readOnly = true)
    override fun getUnreadCountByUserId(receiverId: String): Int = dao.count(
        Criteria(MsgReceive::receiverId eq receiverId)
            .addAnd(MsgReceive::receiveStatusDictCode inList MsgReceiveStatusEnum.UNREAD_CODES.toList())
    )

    override fun markRead(id: String): Boolean {
        val current = dao.get(id) ?: return false
        // Skip records already in READ / DELETED state to avoid repeatedly triggering downstream audit side effects
        if (current.receiveStatusDictCode !in MsgReceiveStatusEnum.UNREAD_CODES) return false
        return dao.updateProperties(
            id,
            mapOf(
                MsgReceive::receiveStatusDictCode.name to MsgReceiveStatusEnum.READ.dictCode,
                MsgReceive::updateTime.name to LocalDateTime.now(),
            )
        )
    }

    override fun markAllReadByUserId(receiverId: String): Int {
        val criteria = Criteria(MsgReceive::receiverId eq receiverId)
            .addAnd(MsgReceive::receiveStatusDictCode inList MsgReceiveStatusEnum.UNREAD_CODES.toList())
        return dao.batchUpdateProperties(
            criteria,
            mapOf(
                MsgReceive::receiveStatusDictCode.name to MsgReceiveStatusEnum.READ.dictCode,
                MsgReceive::updateTime.name to LocalDateTime.now(),
            )
        )
    }

}
