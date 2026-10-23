package io.kudos.ability.file.local.init

import io.kudos.ability.file.common.IDeleteService
import io.kudos.ability.file.common.code.FileErrorCode
import io.kudos.ability.file.common.entity.DeleteFileModel
import io.kudos.ability.file.local.init.properties.LocalProperties
import io.kudos.base.error.ServiceException
import io.kudos.base.logger.LogFactory
import org.springframework.beans.factory.annotation.Autowired
import java.nio.file.Files

/**
 * Local disk file deletion service.
 *
 * Uses [LocalFilePaths] to reject traversal and symbolic links below the storage root.
 * Refuses to delete directories (only file-level deletion is supported).
 *
 * @author K
 * @author AI: Codex
 * @since 1.0.0
 */
class LocalDeleteService : IDeleteService {

    @Autowired
    private lateinit var properties: LocalProperties

    override fun delete(model: DeleteFileModel): Boolean {
        if (!this.isValid(model)) {
            return false
        }

        val baseDir = LocalFilePaths.base(properties.basePath)
        val resolved = try {
            if (properties.basePath!!.isBlank()) throw SecurityException("Blank storage root")
            LocalFilePaths.resolve(baseDir, model.bucketName.toString(), model.filePath.toString().removePrefix("/"))
        } catch (_: SecurityException) {
            log.warn("delete refused: invalid local storage path")
            return false
        }
        val file = resolved.toFile()
        if (file.isDirectory) {
            log.warn("can't delete a folder: {0}", resolved)
            return false
        }
        if (!file.exists()) {
            log.warn("file path is not exists: {0}", resolved)
            throw ServiceException(FileErrorCode.FILE_NO_EXISTS)
        }
        log.debug("file delete: {0}", resolved)
        return Files.deleteIfExists(resolved)
    }

    private val log = LogFactory.getLog(this::class)

}
