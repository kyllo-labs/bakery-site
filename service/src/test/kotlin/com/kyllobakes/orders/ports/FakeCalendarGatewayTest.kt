package com.kyllobakes.orders.ports

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Test
import java.time.Instant

/**
 * Port-contract fidelity of the dev fake (`CalendarGateway.kt`): create is
 * idempotent per external key — a repeated create returns the existing id
 * and preserves the stored record (spec + cancelled flag), matching the
 * real-provider idempotent-create semantics the reconciler relies on.
 */
class FakeCalendarGatewayTest {

    private fun spec(summary: String) = CalendarEventSpec(
        summary = summary,
        start = Instant.parse("2026-12-25T18:00:00Z"),
        end = Instant.parse("2026-12-25T20:00:00Z"),
        description = "synthetic fixture",
    )

    @Test
    fun `duplicate create returns the existing id and preserves the record`() {
        val gw = FakeCalendarGateway()
        val first = gw.create("kyllo-bakes-order-synthetic", spec("first"))
        gw.markCancelled(first)
        // A repeated create (e.g. crash-recovery retry after the stored id was
        // lost) must not reset `cancelled` nor mint a second event.
        val second = gw.create("kyllo-bakes-order-synthetic", spec("second"))
        assertEquals(first, second)
        assertEquals(1, gw.eventCount())
        assertEquals("kyllo-bakes-order-synthetic", gw.externalKeyOf(second))
        assertEquals(true, gw.isCancelled(second))
    }

    @Test
    fun `distinct keys still create distinct events`() {
        val gw = FakeCalendarGateway()
        val a = gw.create("key-a", spec("a"))
        val b = gw.create("key-b", spec("b"))
        assertNotEquals(a, b)
        assertEquals(2, gw.eventCount())
    }
}
