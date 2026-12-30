package com.kyllobakes.orders.service

import java.time.Clock
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap

/**
 * In-memory token bucket for the abuse controls of `order-api.md` §4.3
 * (per-source + coarse global, small burst allowance). Limits come from
 * configuration (`RATE_LIMIT_*`), never hard-coded call sites.
 *
 * Scaffold note: state is per-process; a multi-instance deployment needs a
 * shared counter store — recorded as a known limitation.
 */
class TokenBucketRateLimiter(
    private val clock: Clock,
    private val perMinute: Int,
    private val burst: Int,
    private val globalPerMinute: Int,
) {
    enum class Verdict { ALLOWED, LIMITED }

    private class Bucket(private val capacity: Double, refillPerSecond: Double) {
        private var tokens: Double = capacity
        private var lastRefillNanos: Long = -1

        @Synchronized
        fun tryAcquire(nowNanos: Long, refillPerSecondNow: Double): Boolean {
            if (lastRefillNanos < 0) lastRefillNanos = nowNanos
            val elapsed = Duration.ofNanos(nowNanos - lastRefillNanos).toMillis() / 1000.0
            lastRefillNanos = nowNanos
            tokens = (tokens + elapsed * refillPerSecondNow).coerceAtMost(capacity)
            return if (tokens >= 1.0) {
                tokens -= 1.0
                true
            } else {
                false
            }
        }

        @Synchronized
        fun secondsUntilNextToken(refillPerSecondNow: Double): Long {
            if (tokens >= 1.0) return 0
            val needed = 1.0 - tokens
            return Duration.ofMillis((needed / refillPerSecondNow * 1000).toLong())
                .toSeconds()
                .coerceAtLeast(1)
        }
    }

    private val buckets = ConcurrentHashMap<String, Bucket>()

    /** Check + consume for [key]; returns retry-after seconds when limited. */
    fun tryAcquire(key: String): Pair<Verdict, Long> = check(key, perMinute + burst)

    fun tryAcquireGlobal(): Pair<Verdict, Long> = check("__global__", globalPerMinute)

    private fun check(key: String, perWindow: Int): Pair<Verdict, Long> {
        val refillPerSecond = perWindow / 60.0
        val bucket = buckets.computeIfAbsent(key) { Bucket(perWindow.toDouble(), refillPerSecond) }
        val nowNanos = clock.instant().let { it.epochSecond * 1_000_000_000 + it.nano }
        return if (bucket.tryAcquire(nowNanos, refillPerSecond)) {
            Verdict.ALLOWED to 0
        } else {
            Verdict.LIMITED to bucket.secondsUntilNextToken(refillPerSecond)
        }
    }
}
