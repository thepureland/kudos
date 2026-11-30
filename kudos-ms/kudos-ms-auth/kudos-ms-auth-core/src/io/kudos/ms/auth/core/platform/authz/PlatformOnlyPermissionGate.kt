package io.kudos.ms.auth.core.platform.authz

import io.kudos.ms.auth.common.authz.support.PermissionCodes

/**
 * Permission codes that only a platform administrator may exercise, whatever a tenant role binds.
 *
 * Platform-wide data (tenants, data sources, domains, resources, dictionaries, system parameters)
 * has no tenant of its own to scope by, so the services behind it cannot tell a tenant
 * administrator's change from a platform administrator's. A tenant role that came to hold such a
 * code (bound by a deployment, or `*`) would let a tenant rewrite the platform. The decision point
 * therefore refuses these codes to everyone but platform administrators, except a few read-only
 * lookups every console page needs.
 *
 * Matching follows the grant wildcard rules of [PermissionCodes] (a trailing `*` covers one or more
 * segments).
 *
 * @param platformOnly codes reserved for platform administrators
 * @param tenantAccessible codes that stay open to tenant roles even under [platformOnly]
 * @author AI: Claude Code
 * @since 1.0.0
 */
class PlatformOnlyPermissionGate(
    private val platformOnly: Collection<String>,
    private val tenantAccessible: Collection<String>,
) {

    /** Whether [permissionCode] is reserved for platform administrators. */
    fun isPlatformOnly(permissionCode: String): Boolean =
        PermissionCodes.anyMatches(platformOnly, permissionCode) &&
            !PermissionCodes.anyMatches(tenantAccessible, permissionCode)
}
