package com.kyllobakes.orders.domain

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.UUID

class Uuid7Test {

    @Test
    fun `version and variant bits are RFC 4122 v7`() {
        val id = Uuid7.next(System.currentTimeMillis())
        assertEquals(7, id.version())
        assertEquals(2, id.variant())
    }

    @Test
    fun `time ordering within and across milliseconds`() {
        val t0 = 1_766_054_400_000L // 2026-12-18T08:00:00Z
        val early = Uuid7.next(t0)
        val late = Uuid7.next(t0 + 1)
        // 48-bit big-endian timestamp prefix occupies the first 12 hex digits.
        assertEquals(t0.toString(16).padStart(12, '0'), early.toString().replace("-", "").substring(0, 12))
        assertTrue(
            early.toString().replace("-", "") < late.toString().replace("-", ""),
            "time-ordered ids sort lexicographically",
        )
    }

    @Test
    fun `ids are unique`() {
        val ids = List(1000) { Uuid7.next(System.currentTimeMillis()) }
        assertEquals(1000, ids.toSet().size)
        assertTrue(ids.all { it.version() == 7 })
    }
}
