package io.kudos.ms.auth.core.provider.secret

import io.kudos.ms.auth.core.platform.authz.init.properties.AuthzProperties
import io.kudos.ms.user.common.security.IPlatformAdministratorPolicy
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Pure unit test of [ClientSecretReferenceTenantPolicy]: a tenant's identity provider may only name
 * secrets under that tenant's own path, server-configuration references are reserved to platform
 * tenants and platform administrators, and unknown schemes are refused.
 *
 * @author AI: Claude Code
 * @since 1.0.0
 */
internal class ClientSecretReferenceTenantPolicyUnitTest {

    private val tenantA = "11111111-1111-1111-1111-111111111111"
    private val tenantB = "22222222-2222-2222-2222-222222222222"
    private val platformTenant = "00000000-0000-0000-0000-000000000000"

    private fun policy(platformAdmin: String? = null) = ClientSecretReferenceTenantPolicy(
        ClientSecretReferenceProperties(),
        AuthzProperties().apply { platformAdminTenantIds = setOf(platformTenant) },
    ).also { policy ->
        val field = ClientSecretReferenceTenantPolicy::class.java.getDeclaredField("platformAdministratorPolicy")
        field.isAccessible = true
        field.set(policy, IPlatformAdministratorPolicy { it == platformAdmin })
    }

    @Test
    fun ownTenantReferencesAreAllowedForEveryScheme() {
        val p = policy()
        listOf(
            "vault:oauth/$tenantA/google#client_secret",
            "aws-sm:kudos/auth/$tenantA/google",
            "gcp-sm:my-project/kudos-auth-$tenantA--google",
            "azure-kv:main/kudos-auth-$tenantA--google#value",
        ).forEach { assertTrue(p.isAllowed(tenantA, it), it) }
        assertTrue(p.isAllowed(tenantA, null), "no secret is always fine")
        assertTrue(p.isAllowed(tenantA, " "), "blank means no secret")
    }

    @Test
    fun anotherTenantsReferenceIsRefused() {
        val p = policy()
        listOf(
            "vault:oauth/$tenantB/google",
            "aws-sm:kudos/auth/$tenantB/google",
            "gcp-sm:my-project/kudos-auth-$tenantB--google",
            "azure-kv:main/kudos-auth-$tenantB--google",
        ).forEach { assertFalse(p.isAllowed(tenantA, it), it) }
    }

    @Test
    fun theTenantMustOpenThePathNotMerelyAppearInIt() {
        val p = policy()
        assertFalse(p.isAllowed(tenantA, "vault:oauth/$tenantB/$tenantA/google"))
        assertFalse(p.isAllowed(tenantA, "vault:x/oauth/$tenantA/google"))
        assertFalse(p.isAllowed(tenantA, "vault:oauth/$tenantA"), "the tenant directory itself names no secret")
    }

    @Test
    fun oneTenantIdIsNeverThePrefixOfAnother() {
        val p = policy()
        assertFalse(p.isAllowed("a", "vault:oauth/a-b/google"))
        assertFalse(p.isAllowed("a", "gcp-sm:proj/kudos-auth-a-b--google"))
        assertFalse(p.isAllowed("a", "azure-kv:main/kudos-auth-a-b--google"))
    }

    @Test
    fun serverConfigurationReferencesBelongToPlatformTenantsAndAdministrators() {
        val p = policy(platformAdmin = "root")
        assertFalse(p.isAllowed(tenantA, "env:KUDOS_AUTH_GOOGLE"))
        assertFalse(p.isAllowed(tenantA, "property:kudos.ms.auth.external-secrets.google"))
        assertTrue(p.isAllowed(platformTenant, "env:KUDOS_AUTH_GOOGLE"))
        assertTrue(p.isAllowedToSet(platformTenant, "env:KUDOS_AUTH_GOOGLE", "root"))
        assertFalse(p.isAllowedToSet(platformTenant, "env:KUDOS_AUTH_GOOGLE", "someone-else"))
        assertTrue(p.isAllowedToSet(tenantA, "vault:oauth/$tenantA/google", "someone-else"))
    }

    @Test
    fun unknownOrMalformedSchemesAreRefused() {
        val p = policy()
        assertFalse(p.isAllowed(tenantA, "test:anything"))
        assertFalse(p.isAllowed(tenantA, "oauth/$tenantA/google"))
        assertFalse(p.isAllowed(tenantA, "vault:"))
    }
}
