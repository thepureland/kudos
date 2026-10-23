package io.kudos.ms.auth.provider.emailotp.store

import java.time.Instant
import java.time.Clock
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

internal class InMemoryEmailOtpChallengeStoreTest {
    @Test
    fun `challenge is single issue single consume and bounded attempts`() {
        val now = Instant.parse("2026-08-28T00:00:00Z")
        val store = InMemoryEmailOtpChallengeStore(Clock.fixed(now, ZoneOffset.UTC))
        val challenge = EmailOtpChallenge("tx", "tenant", "email", "code", now.plusSeconds(60), 2)

        assertTrue(store.issue(challenge))
        assertFalse(store.issue(challenge.copy(codeDigest = "attacker")))
        assertEquals(
            EmailOtpVerificationResult.MISMATCH,
            store.verify("tx", "tenant", "email", "wrong", now),
        )
        assertEquals(
            EmailOtpVerificationResult.VERIFIED,
            store.verify("tx", "tenant", "email", "code", now),
        )
        assertEquals(
            EmailOtpVerificationResult.NOT_FOUND,
            store.verify("tx", "tenant", "email", "code", now),
        )

        assertTrue(store.issue(challenge.copy(transactionId = "locked")))
        assertEquals(
            EmailOtpVerificationResult.MISMATCH,
            store.verify("locked", "tenant", "email", "wrong", now),
        )
        assertEquals(
            EmailOtpVerificationResult.ATTEMPTS_EXHAUSTED,
            store.verify("locked", "tenant", "email", "wrong", now),
        )
        assertEquals(
            EmailOtpVerificationResult.NOT_FOUND,
            store.verify("locked", "tenant", "email", "code", now),
        )
    }

    @Test
    fun `expired challenge is removed`() {
        val now = Instant.parse("2026-08-28T00:00:00Z")
        val clock = MutableClock(now)
        val store = InMemoryEmailOtpChallengeStore(clock)
        assertTrue(store.issue(EmailOtpChallenge("tx", "tenant", "email", "code", now.plusSeconds(1), 3)))
        clock.advanceSeconds(1)

        assertEquals(
            EmailOtpVerificationResult.EXPIRED,
            store.verify("tx", "tenant", "email", "code", clock.instant()),
        )
        assertEquals(
            EmailOtpVerificationResult.NOT_FOUND,
            store.verify("tx", "tenant", "email", "code", clock.instant()),
        )
    }

    @Test
    fun `abandoned expired challenges are reclaimed on issue`() {
        val now = Instant.parse("2026-08-28T00:00:00Z")
        val clock = MutableClock(now)
        val store = InMemoryEmailOtpChallengeStore(clock, maxEntries = 1)
        val old = EmailOtpChallenge("abandoned", "tenant", "email", "code", now.plusSeconds(1), 3)
        assertTrue(store.issue(old))
        clock.advanceSeconds(1)

        assertTrue(store.issue(old.copy(transactionId = "new", expiresAt = clock.instant().plusSeconds(60))))
        assertEquals(EmailOtpVerificationResult.NOT_FOUND, store.verify("abandoned", "tenant", "email", "code", clock.instant()))
    }

    @Test
    fun `capacity refuses new challenges without evicting a live challenge`() {
        val now = Instant.parse("2026-08-28T00:00:00Z")
        val store = InMemoryEmailOtpChallengeStore(Clock.fixed(now, ZoneOffset.UTC), maxEntries = 1)
        val challenge = EmailOtpChallenge("existing", "tenant", "email", "code", now.plusSeconds(60), 3)
        assertTrue(store.issue(challenge))
        assertFalse(store.issue(challenge.copy(transactionId = "other")))
        assertEquals(EmailOtpVerificationResult.VERIFIED, store.verify("existing", "tenant", "email", "code", now))
        assertTrue(store.issue(challenge.copy(transactionId = "other")))
    }

    private class MutableClock(private var current: Instant) : Clock() {
        override fun getZone(): ZoneId = ZoneOffset.UTC
        override fun withZone(zone: ZoneId): Clock = this
        override fun instant(): Instant = current
        fun advanceSeconds(seconds: Long) { current = current.plusSeconds(seconds) }
    }
}
