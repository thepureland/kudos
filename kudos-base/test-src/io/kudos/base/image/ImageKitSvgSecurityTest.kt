package io.kudos.base.image

import com.sun.net.httpserver.HttpServer
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.awt.Color
import java.net.InetSocketAddress
import java.nio.file.Path
import java.util.Base64
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertFails

internal class ImageKitSvgSecurityTest {
    @TempDir
    lateinit var tempDir: Path

    private val redSvg = """<svg xmlns="http://www.w3.org/2000/svg" width="2" height="2"><rect width="2" height="2" fill="red"/></svg>"""

    private fun imageSvg(uri: String) = """
        <svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink" width="2" height="2">
          <image width="2" height="2" xlink:href="$uri"/>
        </svg>
    """.trimIndent()

    @Test
    fun external_local_image_is_rejected() {
        val secretImage = tempDir.resolve("private.svg").toFile().apply { writeText(redSvg) }
        assertFails { ImageKit.renderSvgToImage(imageSvg(secretImage.toURI().toString()), 2, 2) }
    }

    @Test
    fun external_http_resources_are_rejected_without_making_requests() {
        val requests = AtomicInteger()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            requests.incrementAndGet()
            val content = redSvg.toByteArray()
            exchange.responseHeaders.set("Content-Type", "image/svg+xml")
            exchange.sendResponseHeaders(200, content.size.toLong())
            exchange.responseBody.use { it.write(content) }
            exchange.close()
        }
        server.start()
        try {
            val uri = "http://127.0.0.1:${server.address.port}/private.svg"
            assertFails { ImageKit.renderSvgToImage(imageSvg(uri), 2, 2) }
            assertEquals(0, requests.get())
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun document_type_and_entities_are_rejected() {
        val svg = """
            <!DOCTYPE svg [<!ENTITY value "expanded">]>
            <svg xmlns="http://www.w3.org/2000/svg" width="2" height="2"><text>&value;</text></svg>
        """.trimIndent()
        assertFails { ImageKit.renderSvgToImage(svg, 2, 2) }
    }

    @Test
    fun embedded_image_still_renders() {
        val uri = "data:image/svg+xml;base64,${Base64.getEncoder().encodeToString(redSvg.toByteArray())}"
        val image = ImageKit.renderSvgToImage(imageSvg(uri), 2, 2)
        assertEquals(Color.RED.rgb, image.getRGB(0, 0))
    }

    @Test
    fun inline_fragment_references_still_render() {
        val svg = """
            <svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink" width="10" height="10">
              <defs>
                <linearGradient id="gradient"><stop offset="0" stop-color="#ff0000"/><stop offset="1" stop-color="#ff0000"/></linearGradient>
                <rect id="shape" width="10" height="10" fill="url(#gradient)"/>
              </defs>
              <use xlink:href="#shape"/>
            </svg>
        """.trimIndent()
        val image = ImageKit.renderSvgToImage(svg, 10, 10)
        assertEquals(Color.RED.rgb, image.getRGB(5, 5))
    }
}
