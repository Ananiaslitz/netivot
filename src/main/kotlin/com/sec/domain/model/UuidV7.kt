package com.sec.domain.model

import java.security.SecureRandom
import java.util.UUID

/**
 * RFC 9562 UUIDv7 generator (48-bit Unix epoch milliseconds + 74 random bits)
 * for monotonic B+Tree insertion order in PostgreSQL.
 */
object UuidV7 {
    private val random = SecureRandom()

    fun generate(): UUID {
        val timestampMs = System.currentTimeMillis()
        val randomBytes = ByteArray(10)
        random.nextBytes(randomBytes)

        var msb = (timestampMs and 0xFFFFFFFFFFFFL) shl 16
        // Set version 7 (0111)
        msb = msb or (0x7L shl 12)
        // 12 bits of rand_a
        msb = msb or (((randomBytes[0].toLong() and 0x0FL) shl 8) or (randomBytes[1].toLong() and 0xFFL))

        var lsb = 0L
        for (i in 2 until 10) {
            lsb = (lsb shl 8) or (randomBytes[i].toLong() and 0xFFL)
        }
        // Set IETF variant (10xx)
        lsb = (lsb and 0x3FFFFFFFFFFFFFFFL) or Long.MIN_VALUE

        return UUID(msb, lsb)
    }
}
