package io.kudos.ms.auth.provider.oauth2.support

import java.net.InetAddress
import java.net.URI

/** Baseline SSRF guard for provider endpoints loaded from configuration. */
object ProviderEndpointValidator {

    fun requireSafeHttps(value: String, field: String): String {
        val uri = runCatching { URI(value) }
            .getOrElse { throw IllegalArgumentException("Invalid $field URI", it) }
        require(uri.scheme.equals("https", ignoreCase = true)) { "$field must use HTTPS" }
        val host = requireNotNull(uri.host) { "$field must contain a host" }
        val normalizedHost = host.trimEnd('.')
        require(!normalizedHost.equals("localhost", ignoreCase = true) &&
            !normalizedHost.endsWith(".localhost", ignoreCase = true)
        ) { "$field must not target localhost" }
        if (isIpLiteral(host)) {
            val address = InetAddress.getByName(host)
            require(
                !address.isAnyLocalAddress && !address.isLoopbackAddress &&
                    !address.isLinkLocalAddress && !address.isSiteLocalAddress && !address.isMulticastAddress &&
                    !isUniqueLocalIpv6(address)
            ) { "$field must not target a private or local address" }
        }
        return uri.toASCIIString()
    }

    private fun isIpLiteral(host: String): Boolean =
        host.contains(':') || host.all { it.isDigit() || it == '.' }

    // Inet6Address.isSiteLocalAddress only covers the deprecated fec0::/10 range. RFC 4193
    // unique-local unicast addresses (fc00::/7) need a separate check to protect private IPv6 hosts.
    private fun isUniqueLocalIpv6(address: InetAddress): Boolean =
        address.address.size == 16 && (address.address[0].toInt() and 0xfe) == 0xfc
}
