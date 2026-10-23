package io.kudos.ms.user.core.passport.service

import io.kudos.ability.security.common.init.SecurityCommonAutoConfiguration
import io.kudos.base.security.PasswordKit
import io.kudos.ms.user.common.account.vo.UserAccountCacheEntry
import io.kudos.ms.user.common.passport.enums.ChangePasswordResultEnum
import io.kudos.ms.user.common.passport.enums.PassportLoginStatusEnum
import io.kudos.ms.user.common.passport.vo.request.ChangePasswordRequest
import io.kudos.ms.user.common.passport.vo.request.PassportLoginRequest
import io.kudos.ms.user.common.passport.vo.request.VerifyPasswordRequest
import io.kudos.ms.user.core.account.dao.UserAccountDao
import io.kudos.ms.user.core.account.model.po.UserAccount
import io.kudos.ms.user.core.account.service.iservice.IUserAccountService
import io.kudos.ms.user.core.login.service.iservice.IUserLogLoginService
import io.kudos.ms.user.core.passport.security.AuthenticationAttemptLimitProperties
import io.kudos.ms.user.core.passport.security.DefaultAuthenticationAttemptLimiter
import io.kudos.ms.user.core.passport.security.InMemoryAuthenticationAttemptStore
import io.kudos.ms.user.core.passport.service.impl.PassportService
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when` as whenCalled
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

internal class PassportCredentialRateLimitTest {
    private val clock = MutableClock()
    private val accounts = mock(IUserAccountService::class.java)
    private val dao = mock(UserAccountDao::class.java)
    private val limits = AuthenticationAttemptLimitProperties().apply {
        principalMaxAttempts = 100
        passwordFailureMaxAttempts = 2
        securityPasswordFailureMaxAttempts = 2
        passwordFailureWindowSeconds = 60
        securityPasswordFailureWindowSeconds = 60
    }
    private val service = PassportService(
        accounts, dao, mock(IUserLogLoginService::class.java),
        SecurityCommonAutoConfiguration().passwordEncoder(),
        DefaultAuthenticationAttemptLimiter(InMemoryAuthenticationAttemptStore(clock), limits),
    )
    private val plain = "correct-password-123"
    private val hash = PasswordKit.hash(plain, strength = 4)

    private fun account(id: String = "u1", username: String = "alice") {
        val po = mock(UserAccount::class.java)
        whenCalled(po.id).thenReturn(id)
        whenCalled(po.tenantId).thenReturn("tenant1")
        whenCalled(po.username).thenReturn(username)
        whenCalled(po.loginPassword).thenReturn(hash)
        whenCalled(po.securityPassword).thenReturn(hash)
        whenCalled(dao.get(id)).thenReturn(po)
    }

    @Test
    fun loginPasswordVerificationAndChangeShareFailureBudgetAndRecoverAfterExpiry() {
        account()
        assertFalse(service.verifyPassword(VerifyPasswordRequest("u1", "wrong")))
        assertEquals(ChangePasswordResultEnum.OLD_PASSWORD_WRONG,
            service.changePassword(ChangePasswordRequest("u1", "wrong", "new-password")))
        assertFalse(service.verifyPassword(VerifyPasswordRequest("u1", plain)))
        assertEquals(ChangePasswordResultEnum.RATE_LIMITED,
            service.changePassword(ChangePasswordRequest("u1", plain, "new-password")))
        verify(accounts, never()).resetPassword("u1", "new-password")

        clock.now += 60_001
        assertTrue(service.verifyPassword(VerifyPasswordRequest("u1", plain)))
    }

    @Test
    fun securityPasswordVerificationAndChangeShareTheirOwnFailureBudget() {
        account()
        assertFalse(service.verifySecurityPassword(VerifyPasswordRequest("u1", "wrong")))
        assertEquals(ChangePasswordResultEnum.OLD_PASSWORD_WRONG,
            service.changeSecurityPassword(ChangePasswordRequest("u1", "wrong", "new-password")))
        assertFalse(service.verifySecurityPassword(VerifyPasswordRequest("u1", plain)))
        assertEquals(ChangePasswordResultEnum.RATE_LIMITED,
            service.changeSecurityPassword(ChangePasswordRequest("u1", plain, "new-password")))
        verify(accounts, never()).resetSecurityPassword("u1", "new-password")

        // Knowing the login password must neither bypass nor clear the security-password budget.
        assertTrue(service.verifyPassword(VerifyPasswordRequest("u1", plain)))
        assertFalse(service.verifySecurityPassword(VerifyPasswordRequest("u1", plain)))
        clock.now += 60_001
        assertTrue(service.verifySecurityPassword(VerifyPasswordRequest("u1", plain)))
    }

    @Test
    fun failedVerificationDoesNotBlockOtherUsers() {
        account()
        account("u2", "bob")
        repeat(2) { assertFalse(service.verifyPassword(VerifyPasswordRequest("u1", "wrong"))) }
        assertFalse(service.verifyPassword(VerifyPasswordRequest("u1", plain)))
        assertTrue(service.verifyPassword(VerifyPasswordRequest("u2", plain)))
    }

    @Test
    fun successfulVerificationOnlyClearsItsOwnCredentialFailures() {
        account()
        assertFalse(service.verifyPassword(VerifyPasswordRequest("u1", "wrong")))
        assertTrue(service.verifyPassword(VerifyPasswordRequest("u1", plain)))
        assertFalse(service.verifyPassword(VerifyPasswordRequest("u1", "wrong")))
        assertTrue(service.verifyPassword(VerifyPasswordRequest("u1", plain)))
    }

    @Test
    fun successfulLoginDoesNotResetSecurityPasswordFailureBudget() {
        account()
        val user = mock(UserAccountCacheEntry::class.java)
        whenCalled(user.id).thenReturn("u1")
        whenCalled(user.username).thenReturn("alice")
        whenCalled(user.tenantId).thenReturn("tenant1")
        whenCalled(user.loginPassword).thenReturn(hash)
        whenCalled(user.active).thenReturn(true)
        whenCalled(accounts.getUserByTenantIdAndUsername("tenant1", "alice")).thenReturn(user)

        repeat(2) { assertFalse(service.verifySecurityPassword(VerifyPasswordRequest("u1", "wrong"))) }
        assertEquals(PassportLoginStatusEnum.SUCCESS,
            service.login(PassportLoginRequest("tenant1", "alice", plain)).status)
        assertFalse(service.verifySecurityPassword(VerifyPasswordRequest("u1", plain)))
    }

    @Test
    fun requestBudgetBlocksEvenCorrectCredentials() {
        limits.principalMaxAttempts = 1
        account()
        assertTrue(service.verifyPassword(VerifyPasswordRequest("u1", plain)))
        assertFalse(service.verifySecurityPassword(VerifyPasswordRequest("u1", plain)))
        assertEquals(ChangePasswordResultEnum.RATE_LIMITED,
            service.changePassword(ChangePasswordRequest("u1", plain, "new-password")))
    }

    private class MutableClock(var now: Long = 1_000) : Clock() {
        override fun getZone(): ZoneId = ZoneOffset.UTC
        override fun withZone(zone: ZoneId): Clock = this
        override fun instant(): Instant = Instant.ofEpochMilli(now)
        override fun millis(): Long = now
    }
}
