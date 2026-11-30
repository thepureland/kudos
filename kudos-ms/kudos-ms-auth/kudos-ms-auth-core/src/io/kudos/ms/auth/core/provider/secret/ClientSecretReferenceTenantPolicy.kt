package io.kudos.ms.auth.core.provider.secret

import io.kudos.ms.auth.core.platform.authz.init.properties.AuthzProperties
import io.kudos.ms.user.common.security.IPlatformAdministratorPolicy
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.stereotype.Component
import java.util.concurrent.ConcurrentHashMap

/**
 * Where a tenant's identity-provider client secrets may live.
 *
 * Bound from `kudos.ms.auth.secret-reference`.
 *
 * @author AI: Claude Code
 * @since 1.0.0
 */
@Component
@ConfigurationProperties(prefix = "kudos.ms.auth.secret-reference")
open class ClientSecretReferenceProperties {

    /**
     * Per reference scheme, the shape the part after `scheme:` must start with. `{tenantId}` stands for
     * the provider's tenant and `{segment}` for one path segment of the deployment's choosing (a GCP
     * project, an Azure vault alias). A scheme without a template is refused for tenant providers.
     */
    var tenantTemplates: Map<String, String> = mapOf(
        "vault" to "oauth/{tenantId}/",
        "aws-sm" to "kudos/auth/{tenantId}/",
        // Secret names here cannot contain '/', so "--" ends the tenant id: one tenant id can then never
        // be the prefix of another's (tenant ids are UUIDs, which never contain "--").
        "gcp-sm" to "{segment}/kudos-auth-{tenantId}--",
        "azure-kv" to "{segment}/kudos-auth-{tenantId}--",
    )

    /**
     * Schemes that read the server's own configuration (environment variables, properties). They cannot
     * be scoped to a tenant, so only providers of a platform tenant may use them, set by a platform
     * administrator.
     */
    var platformSchemes: Set<String> = setOf("env", "property")
}

/**
 * Ties an identity provider's `clientSecretRef` to the provider's tenant.
 *
 * The secret resolvers only check a reference's format and a deployment-wide prefix, so a tenant
 * administrator could point its provider at another tenant's secret, aim the issuer at a server it
 * controls, and receive that secret in the token request (H1 in the 2026-11-30 review). A reference is
 * therefore admissible only when:
 *
 * - its scheme has a tenant template ([ClientSecretReferenceProperties.tenantTemplates]) and the
 *   reference starts with that template filled in for the provider's tenant; or
 * - its scheme is a platform scheme ([ClientSecretReferenceProperties.platformSchemes]) and the provider
 *   belongs to a platform tenant ([AuthzProperties.platformAdminTenantIds]); setting one additionally
 *   requires a platform administrator ([isAllowedToSet]).
 *
 * The check runs when a reference is written and again whenever one is resolved or verified, so rows
 * stored before this policy cannot be used either.
 *
 * @author AI: Claude Code
 * @since 1.0.0
 */
@Component
open class ClientSecretReferenceTenantPolicy(
    private val properties: ClientSecretReferenceProperties,
    private val authzProperties: AuthzProperties,
) {

    @Autowired(required = false)
    private var platformAdministratorPolicy: IPlatformAdministratorPolicy? = null

    init {
        // A template whose tenant id is not closed off ("oauth/" or "oauth/{tenantId}") would let one tenant
        // reach every tenant's secrets, or those of tenants whose id it prefixes.
        properties.tenantTemplates.forEach { (scheme, template) ->
            require(Regex(Regex.escape(TENANT) + "(/|--)").containsMatchIn(template)) {
                "kudos.ms.auth.secret-reference.tenant-templates.$scheme must contain {tenantId} followed by '/' or '--'"
            }
        }
    }

    private val patterns = ConcurrentHashMap<String, Regex>()

    /** Whether a provider of [tenantId] may use [reference] (a blank reference means no secret). */
    open fun isAllowed(tenantId: String, reference: String?): Boolean {
        val ref = reference?.trim()?.takeIf(String::isNotEmpty) ?: return true
        val scheme = ref.substringBefore(':', missingDelimiterValue = "").lowercase()
        val target = ref.substringAfter(':', missingDelimiterValue = "")
        if (scheme.isEmpty() || target.isEmpty() || tenantId.isBlank()) return false
        if (scheme in properties.platformSchemes) return tenantId in authzProperties.platformAdminTenantIds
        val template = properties.tenantTemplates[scheme] ?: return false
        return patterns.computeIfAbsent("$scheme|$tenantId") { templatePattern(template, tenantId) }.containsMatchIn(target)
    }

    /** Whether [actorUserId] may store [reference] on a provider of [tenantId]. */
    open fun isAllowedToSet(tenantId: String, reference: String?, actorUserId: String): Boolean {
        if (!isAllowed(tenantId, reference)) return false
        val scheme = reference?.trim()?.substringBefore(':', missingDelimiterValue = "")?.lowercase() ?: return true
        if (scheme !in properties.platformSchemes) return true
        return platformAdministratorPolicy?.isPlatformAdministrator(actorUserId) == true
    }

    /** The template, anchored at the start of the reference body, with its placeholders resolved. */
    private fun templatePattern(template: String, tenantId: String): Regex {
        val pattern = StringBuilder("^")
        var rest = template
        while (rest.isNotEmpty()) {
            when {
                rest.startsWith(TENANT) -> { pattern.append(Regex.escape(tenantId)); rest = rest.removePrefix(TENANT) }
                rest.startsWith(SEGMENT) -> { pattern.append("[^/#]+"); rest = rest.removePrefix(SEGMENT) }
                else -> {
                    val next = listOf(rest.indexOf(TENANT), rest.indexOf(SEGMENT)).filter { it > 0 }.minOrNull() ?: rest.length
                    pattern.append(Regex.escape(rest.substring(0, next)))
                    rest = rest.substring(next)
                }
            }
        }
        return Regex(pattern.toString())
    }

    private companion object {
        const val TENANT = "{tenantId}"
        const val SEGMENT = "{segment}"
    }
}
