package io.kudos.ms.user.core.passport.security

import java.time.Clock
import java.util.TreeMap
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** Single-node fixed-window store used only when the deployment has no Kudos Redis runtime. */
open class InMemoryAuthenticationAttemptStore(
    private val clock: Clock = Clock.systemUTC(),
    private val maxEntries: Int = 100_000,
) : IAuthenticationAttemptStore {
    private val lock = ReentrantLock()
    private val windows = HashMap<String, Window>()
    private val expirations = TreeMap<Long, MutableSet<String>>()

    init { require(maxEntries > 0) { "Authentication attempt capacity must be positive" } }

    override fun inspect(buckets: List<AuthenticationAttemptBucket>): AuthenticationAttemptStoreDecision =
        evaluate(buckets, consume = false)

    override fun consume(buckets: List<AuthenticationAttemptBucket>): AuthenticationAttemptStoreDecision =
        evaluate(buckets, consume = true)

    override fun clear(keys: Collection<String>) {
        lock.withLock { keys.forEach(::remove) }
    }

    private fun evaluate(
        buckets: List<AuthenticationAttemptBucket>,
        consume: Boolean,
    ): AuthenticationAttemptStoreDecision = lock.withLock {
        if (buckets.isEmpty()) return AuthenticationAttemptStoreDecision.ALLOWED
        val now = clock.millis()
        buckets.forEach(::validate)
        expire(now)
        val blockedUntil = buckets.mapNotNull { bucket ->
            windows[bucket.key]?.takeIf { it.count >= bucket.maxAttempts }?.expiresAtMillis
        }.maxOrNull()
        if (blockedUntil != null) {
            return AuthenticationAttemptStoreDecision(
                allowed = false,
                retryAfterSeconds = ((blockedUntil - now).coerceAtLeast(1) + 999) / 1000,
            )
        }
        // Retain live counters when full: evicting one would reset a caller's failure budget.
        // Refuse the entire multi-bucket operation before consuming any counter instead.
        val newKeys = buckets.asSequence().map { it.key }.filterNot(windows::containsKey).toSet()
        if (newKeys.size > maxEntries - windows.size) {
            return AuthenticationAttemptStoreDecision(
                allowed = false,
                retryAfterSeconds = expirations.firstKeyOrNull()?.let {
                    ((it - now).coerceAtLeast(1) + 999) / 1000
                } ?: 1,
            )
        }
        if (consume) {
            buckets.forEach { bucket ->
                val current = windows[bucket.key]
                if (current == null) {
                    val expiresAt = now + bucket.windowSeconds * 1000
                    windows[bucket.key] = Window(1, expiresAt)
                    expirations.getOrPut(expiresAt) { mutableSetOf() }.add(bucket.key)
                } else {
                    current.count++
                }
            }
        }
        AuthenticationAttemptStoreDecision.ALLOWED
    }

    private fun expire(now: Long) {
        while (expirations.isNotEmpty() && expirations.firstKey() <= now) {
            expirations.pollFirstEntry().value.forEach(windows::remove)
        }
    }

    private fun remove(key: String) {
        val window = windows.remove(key) ?: return
        expirations[window.expiresAtMillis]?.let { keys ->
            keys.remove(key)
            if (keys.isEmpty()) expirations.remove(window.expiresAtMillis)
        }
    }

    private fun TreeMap<Long, MutableSet<String>>.firstKeyOrNull(): Long? = if (isEmpty()) null else firstKey()

    private fun validate(bucket: AuthenticationAttemptBucket) {
        require(bucket.key.isNotBlank()) { "Authentication attempt key must not be blank" }
        require(bucket.maxAttempts in 1..MAX_ATTEMPTS) { "Invalid authentication max attempts" }
        require(bucket.windowSeconds in 1..MAX_WINDOW_SECONDS) { "Invalid authentication window" }
    }

    private data class Window(var count: Int, val expiresAtMillis: Long)

    private companion object {
        const val MAX_ATTEMPTS = 100_000
        const val MAX_WINDOW_SECONDS = 604_800L
    }
}
