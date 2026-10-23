package io.kudos.ability.file.local.init

import io.kudos.ability.file.common.AbstractDownLoadService
import io.kudos.ability.file.common.code.FileErrorCode
import io.kudos.ability.file.common.entity.DownloadFileModel
import io.kudos.ability.file.local.init.properties.LocalProperties
import io.kudos.base.error.ServiceException
import org.springframework.beans.factory.annotation.Autowired
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException

/**
 * Local disk file download service. Reads files from `{basePath}/{bucket}/{filePath}`.
 *
 * All calls use [LocalFilePaths] to reject traversal and symbolic links below the storage root.
 *
 * @author K
 * @author AI: Codex
 * @since 1.0.0
 */
class LocalDownLoadService : AbstractDownLoadService() {

    @Autowired
    private lateinit var properties: LocalProperties

    override fun readFileToByte(downloadFileModel: DownloadFileModel<*>): ByteArray {
        return readFileToStream(downloadFileModel).use { it.readBytes() }
    }

    override fun readFileToStream(downloadFileModel: DownloadFileModel<*>): InputStream {
        val file = resolveSafePath(downloadFileModel)
        return try {
            Files.newInputStream(file.toPath(), NOFOLLOW_LINKS)
        } catch (_: NoSuchFileException) {
            throw ServiceException(FileErrorCode.FILE_NO_EXISTS)
        }
    }

    /**
     * Resolves (bucketName, filePath) into an actual [File], ensuring that the resolved path remains under
     * [LocalProperties.basePath] - rejecting traversal attempts such as `..` / absolute paths. Throws
     * [FileErrorCode.FILE_ACCESS_DENY] when traversal is detected.
     */
    private fun resolveSafePath(model: DownloadFileModel<*>): File {
        val baseDir = LocalFilePaths.base(properties.basePath)
        return try {
            // Model.from() retains the bucket separator at the beginning of filePath.
            LocalFilePaths.resolve(baseDir, model.bucketName.toString(), model.filePath.toString().removePrefix("/"))
                .toFile()
        } catch (_: SecurityException) {
            throw ServiceException(FileErrorCode.FILE_ACCESS_DENY)
        }
    }

}
