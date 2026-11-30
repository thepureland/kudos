package io.kudos.ms.msg.core.instance.service.impl

import io.kudos.ms.msg.common.instance.vo.MsgInstanceCacheEntry
import io.kudos.ms.msg.core.instance.dao.MsgInstanceDao
import io.kudos.ms.msg.core.instance.model.po.MsgInstance
import io.kudos.ms.msg.core.instance.service.iservice.IMsgInstanceService
import io.kudos.ms.msg.core.support.security.MsgTenantOwnedCrudService
import io.kudos.ms.msg.core.template.dao.MsgTemplateDao
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional


/**
 * Message instance business service.
 *
 * @author K
 * @author AI: Codex
 * @author AI: Claude Code
 * @since 1.0.0
 */
@Service
@Transactional
open class MsgInstanceService(
    dao: MsgInstanceDao
) : MsgTenantOwnedCrudService<MsgInstance, MsgInstanceDao>(dao), IMsgInstanceService {

    override fun newEntity(): MsgInstance = MsgInstance()

    @Autowired
    private lateinit var templateDao: MsgTemplateDao

    /** An instance may only be rendered from a template of its own tenant. */
    override fun assertReferencesIn(tenantId: String, entity: MsgInstance) {
        val templateId = entity.templateId?.takeIf(String::isNotBlank) ?: return
        require(templateDao.get(templateId)?.tenantId == tenantId) { "Message template not found in this tenant" }
    }

    @Transactional(readOnly = true)
    override fun getInstanceById(id: String): MsgInstanceCacheEntry? =
        dao.getAs<MsgInstanceCacheEntry>(id)

}
