package com.sec.domain.model

import java.security.SecureRandom
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

/**
 * RFC 9562 Section 6.2 (Method 1) monotonic UUIDv7 generator:
 * 48-bit Unix epoch milliseconds + 12-bit monotonic intra-ms counter (rand_a) + 62-bit random (rand_b).
 */
object UuidV7 {
    private val threadRandom = ThreadLocal.withInitial { SecureRandom() }
    private val lastState = AtomicLong(0L) // (timestampMs shl 12) or seq12

    fun generate(): UUID {
        val state = nextMonotonicState()
        val timestampMs = state ushr 12
        val seq12 = state and 0xFFFL

        var msb = (timestampMs and 0xFFFFFFFFFFFFL) shl 16
        // Version 7 (0111)
        msb = msb or (0x7L shl 12)
        // 12-bit monotonic counter in rand_a
        msb = msb or seq12

        val randomBytes = ByteArray(8)
        threadRandom.get().nextBytes(randomBytes)
        var lsb = 0L
        for (i in 0 until 8) {
            lsb = (lsb shl 8) or (randomBytes[i].toLong() and 0xFFL)
        }
        // IETF variant (10xx)
        lsb = (lsb and 0x3FFFFFFFFFFFFFFFL) or Long.MIN_VALUE

        return UUID(msb, lsb)
    }

    private fun nextMonotonicState(): Long {
        while (true) {
            val prev = lastState.get()
            val prevTs = prev ushr 12
            val nowMs = System.currentTimeMillis()
            val next = if (nowMs > prevTs) {
                nowMs shl 12
            } else {
                // Same ms or slight clock rollback: increment 12-bit counter (carries into ts+1 on overflow)
                prev + 1L
            }
            if (lastState.compareAndSet(prev, next)) {
                return next
            }
        }
    }
}
