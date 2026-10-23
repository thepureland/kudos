package io.kudos.ability.file.local.init

import io.kudos.ability.file.common.AbstractUploadService
import io.kudos.ability.file.common.code.FileErrorCode
import io.kudos.ability.file.common.compress.CompressionPipeline
import io.kudos.ability.file.common.entity.UploadFileModel
import io.kudos.ability.file.local.init.properties.LocalProperties
import io.kudos.base.error.ServiceException
import io.kudos.base.lang.string.RandomStringKit
import org.springframework.beans.factory.annotation.Autowired
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption.CREATE
import java.nio.file.StandardOpenOption.TRUNCATE_EXISTING


/**
 * Local disk file upload service. Writes the uploaded InputStream to `{basePath}/{bucket}/{fileDir}/{name}`,
 * creating intermediate directories on demand. `fileDir` comes from [AbstractUploadService.dispatchFileDir]
 * (containing tenant / category / date).
 *
 * @author K
 * @author AI: Codex
 * @since 1.0.0
 */
open class LocalUploadService : AbstractUploadService() {

    /** Local storage configuration, providing parameters such as basePath. */
    @Autowired
    private lateinit var properties: LocalProperties

    /**
     * Writes the upload stream to the local disk at `{basePath}/{bucket}/{fileDir}/{name}`.
     *
     * Implementation details:
     * - When file name is unspecified, generates one using UUID + suffix to avoid name collisions within fileDir
     * - Goes through [CompressionPipeline], with compression decided by [UploadFileModel.compressionConfig]
     * - Return value replaces platform separators with `/` - on Windows the stored path can still be directly
     *   concatenated into a URL
     * - Does not expose basePath in the return value, so upper layers do not depend on the concrete disk layout
     *
     * @param model upload request
     * @param fileDir relative directory allocated by [AbstractUploadService.dispatchFileDir]
     * @return relative path without basePath (first character is `/`)
     * @throws ServiceException error code [FileErrorCode.FILE_UPLOAD_FAIL] when writing to disk fails
     * @author K
     * @author AI: Codex
     * @since 1.0.0
     */
    override fun saveFile(model: UploadFileModel<*>, fileDir: String): String {
        val relativeDir = model.bucketName?.takeIf { it.isNotBlank() }
            ?.let { "$it/$fileDir" }
            ?: fileDir
        val baseDir = LocalFilePaths.base(properties.basePath)
        try {
            val fName = resolveFileName(model)
            val targetDir = LocalFilePaths.resolve(baseDir, relativeDir)
            val targetFile = LocalFilePaths.resolve(baseDir, relativeDir, fName)
            Files.createDirectories(targetDir)
            LocalFilePaths.check(baseDir, targetFile)
            val writtenPath = requireNotNull(model.inputStreamSource) { "inputStreamSource is null" }.getInputStream().use { inputStream ->
                val result = CompressionPipeline.compress(inputStream, targetFile.toString(), model.compressionConfig)
                // Compressors may change the suffix (e.g. .webp). Check the actual output too.
                val output = LocalFilePaths.check(baseDir, Path.of(result.getOutputFilePath()))
                Files.newOutputStream(output, CREATE, TRUNCATE_EXISTING, NOFOLLOW_LINKS).use { out ->
                    result.outputStream?.writeTo(out) ?: inputStream.copyTo(out)
                }
                output
            }
            return "/${baseDir.relativize(writtenPath).toString().replace('\\', '/')}"
        } catch (e: Exception) {
            throw ServiceException(FileErrorCode.FILE_UPLOAD_FAIL, e)
        }
    }

    private fun resolveFileName(model: UploadFileModel<*>): String {
        val fileName = model.fileName?.takeUnless { it.isBlank() }
            ?: "${RandomStringKit.uuid()}.${model.fileSuffix}"
        if (fileName.contains("..") || fileName.contains('/') || fileName.contains('\\')) {
            throw ServiceException(FileErrorCode.FILE_UPLOAD_FAIL, IllegalArgumentException("invalid fileName: $fileName"))
        }
        return fileName
    }

    /**
     * Local storage does not expose an absolute path prefix; returns an empty string.
     * When concatenating URLs, callers need to map it to a static resource servlet/route themselves.
     *
     * @return always an empty string
     * @author K
     * @author AI: Codex
     * @since 1.0.0
     */
    override fun pathPrefix(): String {
        // local directory is not exposed externally
        return ""
    }

}
