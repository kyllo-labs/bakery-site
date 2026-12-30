package com.kyllobakes.orders.domain

import java.security.SecureRandom
import java.util.UUID

/**
 * Time-ordered UUIDv7 generation (`order-api.md` §3: "UUIDv7 recommended";
 * `order-schema.md` §2.2: "App generates UUIDv7"). 48-bit big-endian
 * millisecond timestamp, version 7, RFC 4122 variant, rest random.
 */
object Uuid7 {
    private val random = SecureRandom()

    fun next(nowMillis: Long = System.currentTimeMillis()): UUID {
        val bytes = ByteArray(16)
        random.nextBytes(bytes)
        bytes[0] = (nowMillis shr 40).toByte()
        bytes[1] = (nowMillis shr 32).toByte()
        bytes[2] = (nowMillis shr 24).toByte()
        bytes[3] = (nowMillis shr 16).toByte()
        bytes[4] = (nowMillis shr 8).toByte()
        bytes[5] = nowMillis.toByte()
        bytes[6] = ((bytes[6].toInt() and 0x0F) or 0x70).toByte() // version 7
        bytes[8] = ((bytes[8].toInt() and 0x3F) or 0x80).toByte() // IETF variant
        val msb = (0..7).fold(0L) { acc, i -> (acc shl 8) or (bytes[i].toLong() and 0xFF) }
        val lsb = (8..15).fold(0L) { acc, i -> (acc shl 8) or (bytes[i].toLong() and 0xFF) }
        return java.util.UUID(msb, lsb)
    }
}
