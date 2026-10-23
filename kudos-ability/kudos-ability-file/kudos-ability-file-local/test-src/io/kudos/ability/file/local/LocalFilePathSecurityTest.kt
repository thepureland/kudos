package io.kudos.ability.file.local

import io.kudos.ability.file.common.code.FileErrorCode
import io.kudos.ability.file.common.entity.DeleteFileModel
import io.kudos.ability.file.common.entity.DownloadFileModel
import io.kudos.ability.file.common.entity.UploadFileModel
import io.kudos.ability.file.local.init.LocalDeleteService
import io.kudos.ability.file.local.init.LocalDownLoadService
import io.kudos.ability.file.local.init.LocalUploadService
import io.kudos.ability.file.local.init.properties.LocalProperties
import io.kudos.base.error.ServiceException
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.springframework.core.io.ByteArrayResource
import org.springframework.core.io.InputStreamSource
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Regression coverage for links bypassing lexical root checks and traversal within the storage root. */
internal class LocalFilePathSecurityTest {
    @TempDir
    lateinit var tempDir: Path

    private lateinit var root: Path
    private lateinit var outside: Path
    private lateinit var download: LocalDownLoadService
    private lateinit var upload: LocalUploadService
    private lateinit var delete: LocalDeleteService

    @BeforeEach
    fun setUp() {
        root = Files.createDirectory(tempDir.resolve("storage"))
        outside = Files.createDirectory(tempDir.resolve("outside"))
        val properties = LocalProperties().apply { basePath = root.toString() }
        download = configure(LocalDownLoadService(), properties)
        upload = configure(LocalUploadService(), properties)
        delete = configure(LocalDeleteService(), properties)
    }

    private fun <T : Any> configure(service: T, properties: LocalProperties): T = service.apply {
        javaClass.getDeclaredField("properties").apply { isAccessible = true }.set(service, properties)
    }

    private fun downloadModel(path: String) = DownloadFileModel<InputStreamSource>().apply {
        bucketName = "bucket"
        filePath = path
    }

    private fun deleteModel(path: String) = DeleteFileModel().apply {
        bucketName = "bucket"
        filePath = path
    }

    private fun uploadModel() = UploadFileModel<ByteArrayResource>().apply {
        bucketName = "bucket"
        category = "documents"
        fileName = "file.txt"
        inputStreamSource = ByteArrayResource("replacement".toByteArray())
    }

    private fun compressedUploadModel() = uploadModel().apply {
        fileName = "image.jpg"
        inputStreamSource = ByteArrayResource(ByteArrayOutputStream().use { output ->
            ImageIO.write(BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB), "jpg", output)
            output.toByteArray()
        })
        compressionConfig.enabled = true
        compressionConfig.webp = true
    }

    @Test
    fun linked_parent_cannot_read_write_or_delete_external_files() {
        val secret = Files.writeString(outside.resolve("file.txt"), "secret")
        Files.createSymbolicLink(root.resolve("bucket"), outside)

        assertEquals(FileErrorCode.FILE_ACCESS_DENY,
            assertFailsWith<ServiceException> { download.download(downloadModel("file.txt")) }.errorCode)
        assertEquals(FileErrorCode.FILE_ACCESS_DENY,
            assertFailsWith<ServiceException> { download.downloadStream(downloadModel("file.txt")) }.errorCode)
        assertEquals(FileErrorCode.FILE_UPLOAD_FAIL,
            assertFailsWith<ServiceException> { upload.fileUpload(uploadModel()) }.errorCode)
        assertFalse(delete.delete(deleteModel("file.txt")))
        assertEquals("secret", Files.readString(secret))
        assertFalse(Files.exists(outside.resolve("documents")))
    }

    @Test
    fun linked_file_cannot_read_or_overwrite_external_file() {
        val secret = Files.writeString(outside.resolve("secret.txt"), "secret")
        val directory = Files.createDirectories(root.resolve("bucket/documents"))
        Files.createSymbolicLink(directory.resolve("file.txt"), secret)

        assertEquals(FileErrorCode.FILE_ACCESS_DENY,
            assertFailsWith<ServiceException> { download.download(downloadModel("documents/file.txt")) }.errorCode)
        assertEquals(FileErrorCode.FILE_UPLOAD_FAIL,
            assertFailsWith<ServiceException> { upload.fileUpload(uploadModel()) }.errorCode)
        assertFalse(delete.delete(deleteModel("documents/file.txt")))
        assertEquals("secret", Files.readString(secret))
        assertTrue(Files.isSymbolicLink(directory.resolve("file.txt")))
    }

    @Test
    fun dangling_link_cannot_be_used_to_create_external_file() {
        val externalTarget = outside.resolve("created.txt")
        val directory = Files.createDirectories(root.resolve("bucket/documents"))
        Files.createSymbolicLink(directory.resolve("file.txt"), externalTarget)

        assertFailsWith<ServiceException> { upload.fileUpload(uploadModel()) }
        assertFalse(Files.exists(externalTarget))
    }

    @Test
    fun traversal_within_storage_cannot_switch_bucket_or_tenant() {
        Files.createDirectories(root.resolve("victim"))
        Files.writeString(root.resolve("victim/secret.txt"), "secret")
        Files.createDirectories(root.resolve("bucket"))

        assertEquals(FileErrorCode.FILE_ACCESS_DENY,
            assertFailsWith<ServiceException> { download.download(downloadModel("../victim/secret.txt")) }.errorCode)
        assertEquals(FileErrorCode.FILE_UPLOAD_FAIL, assertFailsWith<ServiceException> {
            upload.fileUpload(uploadModel().apply { tenantId = "../victim" })
        }.errorCode)
        assertFalse(Files.exists(root.resolve("victim/documents/file.txt")))
    }

    @Test
    fun ordinary_upload_and_paths_parsed_from_full_paths_still_work() {
        val result = upload.fileUpload(uploadModel())
        assertEquals("/bucket/documents/file.txt", result.filePath)
        val model = DownloadFileModel.from(result.filePath!!)
        val content = "replacement".toByteArray()
        assertContentEquals(content, download.download(model))
        assertContentEquals(content, download.downloadStream(model)!!.use { it.readBytes() })
        assertTrue(delete.delete(DeleteFileModel.from(result.filePath!!)))
        assertFalse(Files.exists(root.resolve("bucket/documents/file.txt")))
    }

    @Test
    fun compressed_upload_returns_the_actual_output_path() {
        val result = upload.fileUpload(compressedUploadModel())
        assertEquals("/bucket/documents/image.jpg.webp", result.filePath)
        val bytes = Files.readAllBytes(root.resolve(result.filePath!!.removePrefix("/")))
        assertEquals("RIFF", String(bytes, 0, 4, Charsets.US_ASCII))
        assertEquals("WEBP", String(bytes, 8, 4, Charsets.US_ASCII))
        assertFalse(Files.exists(root.resolve("bucket/documents/image.jpg")))
    }

    @Test
    fun renamed_compression_output_cannot_overwrite_a_linked_file() {
        val secret = Files.writeString(outside.resolve("secret.txt"), "secret")
        val directory = Files.createDirectories(root.resolve("bucket/documents"))
        Files.createSymbolicLink(directory.resolve("image.jpg.webp"), secret)

        assertEquals(FileErrorCode.FILE_UPLOAD_FAIL,
            assertFailsWith<ServiceException> { upload.fileUpload(compressedUploadModel()) }.errorCode)
        assertEquals("secret", Files.readString(secret))
    }
}
