package io.kudos.ability.web.springmvc.filter

import io.kudos.ability.web.springmvc.init.SpringMvcProperties
import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.util.AntPathMatcher
import org.springframework.web.cors.CorsConfiguration
import org.springframework.web.filter.OncePerRequestFilter

/**
 * Refuses state-changing requests that a browser sends on behalf of another site (cross-site request
 * forgery).
 *
 * Identity rides on the servlet session cookie, which the browser attaches to any request to this host,
 * including a form that a foreign page submits. Browsers mark every request with where it came from, so
 * an unsafe request (anything but GET, HEAD, OPTIONS and TRACE) is judged like this:
 *
 * 1. `Sec-Fetch-Site: same-origin` or `none` (typed into the address bar): allowed.
 * 2. Otherwise, when the request carries an `Origin`, it must be this host's own origin or a trusted
 *    front-end origin ([SpringMvcProperties.Csrf.allowedOrigins], else the credentialed CORS origins).
 *    `Origin: null` (sandboxed or file pages) is refused.
 *
 * "This host's own origin" is the request's scheme, host and port as the application sees them. Browsers
 * send `Sec-Fetch-Site` only to HTTPS and localhost, so a plain-HTTP deployment behind a proxy that rewrites
 * Host (or terminates TLS) must either forward the original host (`server.forward-headers-strategy`) or
 * list its public origin in [SpringMvcProperties.Csrf.allowedOrigins]; otherwise same-origin writes get 403.
 * 3. A request with neither header comes from a non-browser client (another service, a script) and is
 *    allowed, unless [SpringMvcProperties.Csrf.rejectMissingOrigin] is set.
 *
 * A refused request gets 403 with a JSON body and never reaches the session or a controller.
 *
 * @author AI: Claude Code
 * @since 1.0.0
 */
open class CrossOriginRequestFilter(
    private val csrf: SpringMvcProperties.Csrf,
    cors: SpringMvcProperties.Cors,
) : OncePerRequestFilter() {

    private val pathMatcher = AntPathMatcher()

    init {
        require(csrf.allowedOrigins.none { '*' in it }) {
            "kudos.ability.web.springmvc.csrf.allowed-origins must list exact origins; '*' would disable CSRF protection"
        }
    }

    /**
     * Trusted front-end origins, exact origins only: the CSRF list when set; otherwise the CORS origins, but
     * only when CORS lets them send cookies (an origin that may not carry credentials has no session to forge
     * with). CORS entries and patterns containing `*` are never trusted, whether or not CORS itself is enabled:
     * a wildcard would widen or switch off the protection.
     */
    private val trustedOrigins = CorsConfiguration().apply {
        allowedOrigins = when {
            csrf.allowedOrigins.isNotEmpty() -> csrf.allowedOrigins
            !cors.allowCredentials -> emptyList()
            cors.allowedOrigins.isNotEmpty() -> cors.allowedOrigins.filterNot { '*' in it }
            else -> cors.allowedOriginPatterns.filterNot { '*' in it }
        }
    }

    override fun shouldNotFilter(request: HttpServletRequest): Boolean =
        !csrf.enabled ||
            request.method.uppercase() in SAFE_METHODS ||
            csrf.excludePathPatterns.any { pathMatcher.match(it, pathWithinApplication(request)) }

    /** The decoded path below the context path, independent of how the dispatcher servlet is mapped. */
    private fun pathWithinApplication(request: HttpServletRequest): String =
        request.servletPath.takeIf { it.isNotEmpty() } ?: (request.pathInfo ?: request.requestURI.removePrefix(request.contextPath))

    override fun doFilterInternal(request: HttpServletRequest, response: HttpServletResponse, chain: FilterChain) {
        if (isAdmissible(request)) {
            chain.doFilter(request, response)
        } else {
            response.status = HttpServletResponse.SC_FORBIDDEN
            response.contentType = "application/json;charset=UTF-8"
            response.writer.write(REJECTION_BODY)
        }
    }

    private fun isAdmissible(request: HttpServletRequest): Boolean {
        val fetchSite = request.getHeader(SEC_FETCH_SITE)?.trim()?.lowercase()
        if (fetchSite == "same-origin" || fetchSite == "none") return true
        val origin = request.getHeader(ORIGIN)?.trim()
        if (origin.isNullOrEmpty()) return fetchSite == null && !csrf.rejectMissingOrigin
        if (origin == "null") return false
        return origin.equals(ownOrigin(request), ignoreCase = true) || trustedOrigins.checkOrigin(origin) != null
    }

    private fun ownOrigin(request: HttpServletRequest): String {
        val scheme = request.scheme.lowercase()
        val port = request.serverPort
        val defaultPort = (scheme == "http" && port == 80) || (scheme == "https" && port == 443) || port <= 0
        return if (defaultPort) "$scheme://${request.serverName}" else "$scheme://${request.serverName}:$port"
    }

    private companion object {
        const val SEC_FETCH_SITE = "Sec-Fetch-Site"
        const val ORIGIN = "Origin"
        val SAFE_METHODS = setOf("GET", "HEAD", "OPTIONS", "TRACE")
        const val REJECTION_BODY =
            """{"code":"CROSS_ORIGIN_REQUEST_REJECTED","message":"Cross-site state-changing requests are not accepted"}"""
    }
}
