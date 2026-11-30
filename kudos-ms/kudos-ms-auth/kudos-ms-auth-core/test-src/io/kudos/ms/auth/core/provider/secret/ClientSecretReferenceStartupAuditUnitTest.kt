package io.kudos.ms.auth.core.provider.secret

import io.kudos.ms.auth.core.platform.authz.init.properties.AuthzProperties
import io.kudos.ms.auth.core.provider.dao.AuthIdentityProviderDao
import io.kudos.ms.auth.core.provider.model.po.AuthIdentityProvider
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when` as whenCalled
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Pure unit test of [ClientSecretReferenceStartupAudit]: it names exactly the active providers whose
 * reference the tenant policy refuses, never echoes a reference, is silent when all comply, and does not
 * break startup when the lookup fails. Also covers the policy's refusal of unsafe template overrides.
 *
 * @author AI: Claude Code
 * @since 1.0.0
 */
internal class ClientSecretReferenceStartupAuditUnitTest {

    private val dao = mock(AuthIdentityProviderDao::class.java)
    private val audit = ClientSecretReferenceStartupAudit(
        dao,
        ClientSecretReferenceTenantPolicy(ClientSecretReferenceProperties(), AuthzProperties()),
    )

    private fun provider(id: String, tenantId: String, ref: String?) = AuthIdentityProvider {
        this.id = id
        this.tenantId = tenantId
        clientSecretRef = ref
    }

    @Test
    fun namesOnlyNonCompliantProvidersAndNeverTheirReference() {
        whenCalled(dao.findAllActive()).thenReturn(
            listOf(
                provider("ok", "t1", "vault:oauth/t1/google"),
                provider("none", "t1", null),
                provider("foreign", "t1", "vault:oauth/t2/google"),
                provider("plain", "t1", "s3cr3t-pasted-into-the-column"),
            ),
        )
        val refused = audit.nonCompliantProviders()
        assertEquals(listOf("foreign (tenant t1, scheme vault)", "plain (tenant t1, scheme ?)"), refused)
        assertFalse(refused.any { "s3cr3t" in it || "oauth/t2" in it }, "$refused")
    }

    @Test
    fun isSilentWhenAllComplyAndToleratesALookupFailure() {
        whenCalled(dao.findAllActive()).thenReturn(listOf(provider("ok", "t1", "vault:oauth/t1/google")))
        assertTrue(audit.nonCompliantProviders().isEmpty())
        audit.auditOnStartup()
        whenCalled(dao.findAllActive()).thenThrow(IllegalStateException("db down"))
        audit.auditOnStartup()
    }

    @Test
    fun aTemplateThatDoesNotCloseOffTheTenantIdIsRefusedAtStartup() {
        listOf("oauth/", "oauth/{tenantId}", "kudos-auth-{tenantId}-").forEach { template ->
            val properties = ClientSecretReferenceProperties().apply { tenantTemplates = mapOf("vault" to template) }
            kotlin.test.assertFailsWith<IllegalArgumentException>(template) {
                ClientSecretReferenceTenantPolicy(properties, AuthzProperties())
            }
        }
    }
}
