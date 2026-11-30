package io.kudos.ms.auth.core.provider.secret

import io.kudos.base.logger.LogFactory
import io.kudos.ms.auth.core.provider.dao.AuthIdentityProviderDao
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.event.EventListener
import org.springframework.stereotype.Component

/**
 * Names, once at startup, the active identity providers whose stored `clientSecretRef` the
 * [ClientSecretReferenceTenantPolicy] refuses. Those providers can no longer sign anyone in until the
 * secret is moved under the tenant's path and the reference updated; the warning lets operators find
 * them before users do. Only ids and schemes are logged, never the reference itself.
 *
 * @author AI: Claude Code
 * @since 1.0.0
 */
@Component
open class ClientSecretReferenceStartupAudit(
    private val providerDao: AuthIdentityProviderDao,
    private val policy: ClientSecretReferenceTenantPolicy,
) {

    private val log = LogFactory.getLog(this::class)

    /** Logs one WARN listing every non-compliant active provider; silent when there are none. */
    @EventListener(ApplicationReadyEvent::class)
    open fun auditOnStartup() {
        val refused = runCatching { nonCompliantProviders() }
            .onFailure { log.warn("Could not audit identity-provider secret references: ${it.message}") }
            .getOrNull() ?: return
        if (refused.isEmpty()) return
        log.warn(
            "${refused.size} active identity provider(s) reference a client secret outside their tenant and " +
                "cannot sign anyone in until it is moved (kudos.ms.auth.secret-reference): " +
                refused.joinToString(", "),
        )
    }

    /** `providerId (tenant, scheme)` for each active provider the policy refuses. */
    open fun nonCompliantProviders(): List<String> =
        providerDao.findAllActive()
            .filterNot { policy.isAllowed(it.tenantId, it.clientSecretRef) }
            .map { "${it.id} (tenant ${it.tenantId}, scheme ${schemeOf(it.clientSecretRef)})" }

    /** The scheme only when it looks like one, so a value stored without a scheme is never echoed. */
    private fun schemeOf(reference: String?): String =
        reference?.substringBefore(':', "")?.takeIf(SCHEME::matches) ?: "?"

    private companion object {
        val SCHEME = Regex("^[a-z][a-z0-9+.-]{0,31}$")
    }
}
