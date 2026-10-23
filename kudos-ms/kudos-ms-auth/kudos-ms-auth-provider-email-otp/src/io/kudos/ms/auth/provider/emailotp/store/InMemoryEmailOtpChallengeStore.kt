package io.kudos.ms.auth.provider.emailotp.store

import java.security.MessageDigest
import java.time.Clock
import java.time.Instant
import java.util.TreeMap

/** Bounded single-node fallback with expiry and atomic one-consume semantics. */
open class InMemoryEmailOtpChallengeStore(
    private val clock: Clock = Clock.systemUTC(),
    private val maxEntries: Int = 10_000,
) : IEmailOtpChallengeStore {
    private data class Entry(val challenge: EmailOtpChallenge, val failures: Int = 0)

    private val entries = HashMap<String, Entry>()
    private val expirations = TreeMap<Instant, MutableSet<String>>()

    init { require(maxEntries > 0) { "Email OTP challenge capacity must be positive" } }

    @Synchronized
    override fun issue(challenge: EmailOtpChallenge): Boolean {
        expire()
        if (!clock.instant().isBefore(challenge.expiresAt) ||
            entries.containsKey(challenge.transactionId) || entries.size >= maxEntries
        ) return false
        entries[challenge.transactionId] = Entry(challenge)
        expirations.getOrPut(challenge.expiresAt) { mutableSetOf() }.add(challenge.transactionId)
        return true
    }

    @Synchronized
    override fun verify(
        transactionId: String,
        tenantDigest: String,
        emailDigest: String,
        codeDigest: String,
        now: Instant,
    ): EmailOtpVerificationResult {
        val current = entries[transactionId] ?: return EmailOtpVerificationResult.NOT_FOUND
        val challenge = current.challenge
        return when {
            !now.isBefore(challenge.expiresAt) -> {
                remove(transactionId)
                EmailOtpVerificationResult.EXPIRED
            }

            current.failures >= challenge.maxAttempts -> {
                remove(transactionId)
                EmailOtpVerificationResult.ATTEMPTS_EXHAUSTED
            }

            !constantTimeEquals(challenge.tenantDigest, tenantDigest) ||
                !constantTimeEquals(challenge.emailDigest, emailDigest) ||
                !constantTimeEquals(challenge.codeDigest, codeDigest) -> {
                val failures = current.failures + 1
                if (failures >= challenge.maxAttempts) {
                    remove(transactionId)
                    EmailOtpVerificationResult.ATTEMPTS_EXHAUSTED
                } else {
                    entries[transactionId] = current.copy(failures = failures)
                    EmailOtpVerificationResult.MISMATCH
                }
            }

            else -> {
                remove(transactionId)
                EmailOtpVerificationResult.VERIFIED
            }
        }
    }

    @Synchronized
    override fun cancel(transactionId: String) {
        remove(transactionId)
    }

    private fun remove(transactionId: String) {
        val removed = entries.remove(transactionId) ?: return
        expirations[removed.challenge.expiresAt]?.let { ids ->
            ids.remove(transactionId)
            if (ids.isEmpty()) expirations.remove(removed.challenge.expiresAt)
        }
    }

    private fun expire() {
        val now = clock.instant()
        while (expirations.isNotEmpty() && !now.isBefore(expirations.firstKey())) {
            expirations.pollFirstEntry().value.forEach(entries::remove)
        }
    }

    private fun constantTimeEquals(left: String, right: String): Boolean =
        MessageDigest.isEqual(left.toByteArray(Charsets.US_ASCII), right.toByteArray(Charsets.US_ASCII))
}
