package io.kudos.ability.web.springmvc.filter

import io.kudos.ability.web.springmvc.init.SpringMvcProperties
import org.springframework.mock.web.MockFilterChain
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * Pure unit test of [CrossOriginRequestFilter]: state-changing requests that a browser sends from another
 * site (a forged form post riding on the session cookie) are refused before they reach the session or a
 * controller, while same-origin pages, configured front-end origins, safe methods and non-browser clients
 * pass through unchanged.
 *
 * @author AI: Claude Code
 * @since 1.0.0
 */
internal class CrossOriginRequestFilterTest {

    private fun filter(
        configure: SpringMvcProperties.() -> Unit = {},
    ): CrossOriginRequestFilter {
        val properties = SpringMvcProperties().apply(configure)
        return CrossOriginRequestFilter(properties.csrf, properties.cors)
    }

    private fun request(method: String = "POST", uri: String = "/api/admin/thing/save") =
        MockHttpServletRequest(method, uri).apply {
            scheme = "https"
            serverName = "app.example.test"
            serverPort = 443
        }

    /** Runs the filter; returns the response and whether the request reached the rest of the chain. */
    private fun run(filter: CrossOriginRequestFilter, request: MockHttpServletRequest): Pair<MockHttpServletResponse, Boolean> {
        val response = MockHttpServletResponse()
        val chain = MockFilterChain()
        filter.doFilter(request, response, chain)
        return response to (chain.request != null)
    }

    private fun assertRejected(filter: CrossOriginRequestFilter, request: MockHttpServletRequest) {
        val (response, passed) = run(filter, request)
        assertEquals(403, response.status)
        assertTrue(response.contentAsString.contains("CROSS_ORIGIN_REQUEST_REJECTED"), response.contentAsString)
        assertEquals(false, passed, "a refused request must not reach the session or a controller")
    }

    private fun assertPassed(filter: CrossOriginRequestFilter, request: MockHttpServletRequest) {
        val (response, passed) = run(filter, request)
        assertEquals(true, passed, "status ${response.status}: ${response.contentAsString}")
    }

    @Test
    fun crossSiteFormPostIsRejected() {
        assertRejected(filter(), request().apply { addHeader("Sec-Fetch-Site", "cross-site") })
    }

    @Test
    fun foreignOriginIsRejectedWithoutFetchMetadata() {
        assertRejected(filter(), request().apply { addHeader("Origin", "https://evil.example.test") })
    }

    @Test
    fun opaqueNullOriginIsRejected() {
        assertRejected(filter(), request().apply { addHeader("Origin", "null") })
    }

    @Test
    fun crossSiteWithForeignOriginIsRejectedForEveryUnsafeMethod() {
        listOf("POST", "PUT", "PATCH", "DELETE").forEach { method ->
            assertRejected(
                filter(),
                request(method).apply {
                    addHeader("Sec-Fetch-Site", "cross-site")
                    addHeader("Origin", "https://evil.example.test")
                },
            )
        }
    }

    @Test
    fun sameOriginRequestPasses() {
        assertPassed(filter(), request().apply { addHeader("Sec-Fetch-Site", "same-origin") })
        assertPassed(filter(), request().apply { addHeader("Origin", "https://app.example.test") })
        assertPassed(filter(), request().apply { addHeader("Sec-Fetch-Site", "none") })
    }

    @Test
    fun devProxyPassesOnFetchMetadataEvenThoughOriginDiffersFromHost() {
        // Vite rewrites Host to the backend but the browser still sees a same-origin request.
        assertPassed(
            filter(),
            request().apply {
                addHeader("Sec-Fetch-Site", "same-origin")
                addHeader("Origin", "http://localhost:5173")
            },
        )
    }

    @Test
    fun configuredFrontEndOriginPasses() {
        val configured = filter { csrf.allowedOrigins = listOf("https://console.example.test") }
        assertPassed(
            configured,
            request().apply {
                addHeader("Sec-Fetch-Site", "same-site")
                addHeader("Origin", "https://console.example.test")
            },
        )
        assertRejected(
            configured,
            request().apply {
                addHeader("Sec-Fetch-Site", "same-site")
                addHeader("Origin", "https://other.example.test")
            },
        )
    }

    @Test
    fun credentialedCorsOriginsAreTrustedWhenNoCsrfOriginsAreConfigured() {
        assertPassed(
            filter {
                cors.allowedOrigins = listOf("https://console.example.test")
                cors.allowCredentials = true
            },
            request().apply {
                addHeader("Sec-Fetch-Site", "cross-site")
                addHeader("Origin", "https://console.example.test")
            },
        )
        // A wildcard pattern is not an exact origin: list such front ends in csrf.allowed-origins instead,
        // even when CORS itself is switched off and its own credential check never runs.
        assertRejected(
            filter {
                cors.enabled = false
                cors.allowedOriginPatterns = listOf("https://*")
                cors.allowCredentials = true
            },
            request().apply { addHeader("Origin", "https://console.example.test") },
        )
    }

    @Test
    fun corsOriginsWithoutCredentialsOrWildcardsAreNotTrusted() {
        val evil = { request().apply { addHeader("Origin", "https://evil.example.test") } }
        // An origin that may not send cookies has no session to forge with, so it earns no trust here.
        assertRejected(filter { cors.allowedOrigins = listOf("https://evil.example.test") }, evil())
        // A bare wildcard would switch the protection off, credentials or not.
        assertRejected(filter { cors.allowedOriginPatterns = listOf("*") }, evil())
        assertRejected(
            filter {
                cors.allowedOriginPatterns = listOf("*")
                cors.allowCredentials = true
            },
            evil(),
        )
        assertFailsWith<IllegalArgumentException> { filter { csrf.allowedOrigins = listOf("*") } }
    }

    @Test
    fun plainHttpBehindAHostRewritingProxyNeedsTheConfiguredPublicOrigin() {
        // No Sec-Fetch-Site over plain HTTP; the proxy rewrote Host to the backend.
        val viaProxy = {
            MockHttpServletRequest("POST", "/api/admin/thing/save").apply {
                scheme = "http"
                serverName = "127.0.0.1"
                serverPort = 8081
                addHeader("Origin", "http://kudos.io:8888")
            }
        }
        assertRejected(filter(), viaProxy())
        assertPassed(filter { csrf.allowedOrigins = listOf("http://kudos.io:8888") }, viaProxy())
    }

    @Test
    fun exclusionsMatchThePathBelowTheContextPath() {
        val excluded = filter { csrf.excludePathPatterns = listOf("/api/public/auth/external/*/callback") }
        val underContext = MockHttpServletRequest("POST", "/app/api/public/auth/external/google/callback").apply {
            contextPath = "/app"
            servletPath = ""
            pathInfo = "/api/public/auth/external/google/callback"
            addHeader("Sec-Fetch-Site", "cross-site")
        }
        assertPassed(excluded, underContext)
    }

    @Test
    fun safeMethodsAreNeverChecked() {
        listOf("GET", "HEAD", "OPTIONS", "TRACE").forEach { method ->
            assertPassed(
                filter(),
                request(method).apply {
                    addHeader("Sec-Fetch-Site", "cross-site")
                    addHeader("Origin", "https://evil.example.test")
                },
            )
        }
    }

    @Test
    fun nonBrowserClientWithoutOriginPassesUnlessConfiguredOtherwise() {
        assertPassed(filter(), request())
        assertRejected(filter { csrf.rejectMissingOrigin = true }, request())
    }

    @Test
    fun excludedPathAndDisabledFilterPass() {
        val crossSite = { uri: String -> request(uri = uri).apply { addHeader("Sec-Fetch-Site", "cross-site") } }
        assertPassed(
            filter { csrf.excludePathPatterns = listOf("/api/public/auth/external/*/callback") },
            crossSite("/api/public/auth/external/google/callback"),
        )
        assertPassed(filter { csrf.enabled = false }, crossSite("/api/admin/thing/save"))
    }

    @Test
    fun defaultsAreSafe() {
        val csrf = SpringMvcProperties().csrf
        assertTrue(csrf.enabled, "protection is on by default")
        assertEquals(emptyList(), csrf.allowedOrigins, "no origin is trusted besides the host itself")
        assertEquals(emptyList(), csrf.excludePathPatterns, "no path is exempt by default")
        assertEquals(false, csrf.rejectMissingOrigin, "service-to-service calls without Origin keep working")
    }
}
