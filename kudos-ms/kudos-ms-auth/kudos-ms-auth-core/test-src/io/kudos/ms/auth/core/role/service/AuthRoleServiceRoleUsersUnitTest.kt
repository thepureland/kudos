package io.kudos.ms.auth.core.role.service

import io.kudos.ms.auth.core.role.cache.UserIdsByRoleIdCache
import io.kudos.ms.auth.core.role.dao.AuthRoleDao
import io.kudos.ms.auth.core.role.service.impl.AuthRoleService
import io.kudos.ms.user.common.account.vo.UserAccountCacheEntry
import io.kudos.ms.user.core.account.cache.UserAccountHashCache
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when` as whenCalled
import java.time.LocalDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Pure-logic unit test for [AuthRoleService.getRoleUsers]: the role's members leave the service with
 * their credential material erased, because the only consumer is the internal RPC endpoint
 * `/api/internal/auth/role/getRoleUsers`, which must never carry password hashes, the TOTP seed or
 * the session key.
 *
 * Collaborators are mocked with Mockito and injected by reflection; no Spring container and no DB.
 *
 * @author AI: Claude Code
 * @since 1.0.0
 */
internal class AuthRoleServiceRoleUsersUnitTest {

    private val userIdsByRoleIdCache = mock(UserIdsByRoleIdCache::class.java)
    private val userAccountHashCache = mock(UserAccountHashCache::class.java)

    private val service = AuthRoleService(mock(AuthRoleDao::class.java)).apply {
        inject("userIdsByRoleIdCache", userIdsByRoleIdCache)
        inject("userAccountHashCache", userAccountHashCache)
    }

    @Test
    fun roleUsersLeaveWithoutCredentials() {
        val first = account("u-2")
        val second = account("u-1")
        whenCalled(userIdsByRoleIdCache.getUserIds("role-1")).thenReturn(listOf("u-2", "u-1"))
        whenCalled(userAccountHashCache.getUsersByIds(listOf("u-2", "u-1")))
            .thenReturn(mapOf("u-1" to second, "u-2" to first))

        val users = service.getRoleUsers("role-1")

        assertEquals(listOf("u-2", "u-1"), users.map { it.id }, "member order follows the role's user ids")
        users.forEach { user ->
            assertNull(user.loginPassword, "loginPassword of ${user.id}")
            assertNull(user.securityPassword, "securityPassword of ${user.id}")
            assertNull(user.authenticationKey, "authenticationKey of ${user.id}")
            assertNull(user.sessionKey, "sessionKey of ${user.id}")
            assertEquals("user-${user.id}", user.username, "non-credential fields are kept")
        }
        assertEquals("login-hash-u-2", first.loginPassword, "the shared cache entry is not mutated")
    }

    @Test
    fun roleWithoutUsersYieldsEmptyList() {
        whenCalled(userIdsByRoleIdCache.getUserIds("role-empty")).thenReturn(emptyList())
        assertTrue(service.getRoleUsers("role-empty").isEmpty())
    }

    private fun account(id: String): UserAccountCacheEntry = UserAccountCacheEntry(
        id = id,
        username = "user-$id",
        tenantId = "tenant-1",
        loginPassword = "login-hash-$id",
        securityPassword = "sec-hash-$id",
        accountTypeDictCode = null,
        accountStatusDictCode = null,
        defaultLocale = null,
        defaultTimezone = null,
        defaultCurrency = null,
        lastLoginTime = null,
        lastLoginIp = null,
        lastLogoutTime = null,
        loginErrorTimes = null,
        securityPasswordErrorTimes = null,
        sessionKey = "session-$id",
        authenticationKey = "totp-$id",
        orgId = "org-1",
        supervisorId = null,
        remark = null,
        active = true,
        builtIn = false,
        createUserId = null,
        createUserName = null,
        createTime = LocalDateTime.of(2026, 1, 1, 0, 0),
        updateUserId = null,
        updateUserName = null,
        updateTime = null,
    )

    private fun Any.inject(field: String, value: Any) {
        val f = AuthRoleService::class.java.getDeclaredField(field)
        f.isAccessible = true
        f.set(this, value)
    }
}
