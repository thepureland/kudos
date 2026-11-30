package io.kudos.ms.auth.core.platform.authz

import io.kudos.ms.auth.core.platform.authz.init.properties.AuthzProperties
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Pure unit test of [PlatformOnlyPermissionGate] with the shipped [AuthzProperties] defaults: the sys
 * module is reserved for platform administrators except the read-only lookups every console page needs,
 * other modules are unaffected, and an empty list switches the gate off.
 *
 * @author AI: Claude Code
 * @since 1.0.0
 */
internal class PlatformOnlyPermissionGateUnitTest {

    private val defaults = AuthzProperties().let {
        PlatformOnlyPermissionGate(it.platformOnlyPermissionCodes, it.tenantAccessiblePermissionCodes)
    }

    @Test
    fun sysWritesAndReadsArePlatformOnly() {
        listOf("sys:dataSource:save", "sys:tenant:update", "sys:resource:delete", "sys:param:pagingSearch", "sys:dict:*")
            .forEach { assertTrue(defaults.isPlatformOnly(it), it) }
    }

    @Test
    fun consoleLookupsStayOpenToTenantRoles() {
        listOf(
            "sys:dictItem:batchGetDictItemMap",
            "sys:i18n:batchGetI18ns",
            "sys:system:getAllActiveSubSystemCodes",
            "sys:tenant:getTenantsBySubSystemCode",
        ).forEach { assertFalse(defaults.isPlatformOnly(it), it) }
    }

    @Test
    fun otherModulesAreUnaffected() {
        listOf("msg:template:save", "auth:role:save", "user:account:save", "system:x:y", "sys:user:read")
            .forEach { assertFalse(defaults.isPlatformOnly(it), it) }
    }

    @Test
    fun anEmptyListSwitchesTheGateOff() {
        assertFalse(PlatformOnlyPermissionGate(emptySet(), emptySet()).isPlatformOnly("sys:dataSource:save"))
    }
}
