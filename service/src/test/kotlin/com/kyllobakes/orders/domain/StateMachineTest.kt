package com.kyllobakes.orders.domain

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Covers the `order-api.md` §5 table: every legal ✅ edge and every
 * representative illegal edge (including all diagonal self-transitions, which
 * are "—" and therefore refused).
 */
class StateMachineTest {

    @Test
    fun `legal edges from new`() {
        assertTrue(StateMachine.isAllowed(OrderStatus.NEW, OrderStatus.ACCEPTED))
        assertTrue(StateMachine.isAllowed(OrderStatus.NEW, OrderStatus.CANCELLED)) // footnote 1
        assertTrue(StateMachine.isAllowed(OrderStatus.NEW, OrderStatus.DECLINED))
    }

    @Test
    fun `legal edges from accepted`() {
        assertTrue(StateMachine.isAllowed(OrderStatus.ACCEPTED, OrderStatus.RESCHEDULED))
        assertTrue(StateMachine.isAllowed(OrderStatus.ACCEPTED, OrderStatus.CANCELLED))
    }

    @Test
    fun `legal edges from rescheduled`() {
        assertTrue(StateMachine.isAllowed(OrderStatus.RESCHEDULED, OrderStatus.ACCEPTED)) // footnote 3
        assertTrue(StateMachine.isAllowed(OrderStatus.RESCHEDULED, OrderStatus.CANCELLED))
    }

    @Test
    fun `new cannot skip straight to rescheduled`() {
        assertFalse(StateMachine.isAllowed(OrderStatus.NEW, OrderStatus.RESCHEDULED))
    }

    @Test
    fun `accepted or rescheduled can never become declined`() {
        // Footnote 2: declining an accepted order is modeled as cancelled.
        assertFalse(StateMachine.isAllowed(OrderStatus.ACCEPTED, OrderStatus.DECLINED))
        assertFalse(StateMachine.isAllowed(OrderStatus.RESCHEDULED, OrderStatus.DECLINED))
    }

    @Test
    fun `terminal states allow nothing`() {
        for (to in OrderStatus.entries) {
            assertFalse(StateMachine.isAllowed(OrderStatus.CANCELLED, to), "cancelled -> $to")
            assertFalse(StateMachine.isAllowed(OrderStatus.DECLINED, to), "declined -> $to")
        }
    }

    @Test
    fun `self transitions are diagonal cells and refused`() {
        for (from in OrderStatus.entries) {
            assertFalse(StateMachine.isAllowed(from, from), "$from -> $from")
        }
    }

    @Test
    fun `back edges are refused`() {
        assertFalse(StateMachine.isAllowed(OrderStatus.ACCEPTED, OrderStatus.NEW))
        assertFalse(StateMachine.isAllowed(OrderStatus.RESCHEDULED, OrderStatus.NEW))
        assertFalse(StateMachine.isAllowed(OrderStatus.DECLINED, OrderStatus.ACCEPTED))
        assertFalse(StateMachine.isAllowed(OrderStatus.CANCELLED, OrderStatus.DECLINED))
    }

    @Test
    fun `allowed targets match the table for 409 bodies`() {
        assertEquals(
            setOf(OrderStatus.ACCEPTED, OrderStatus.CANCELLED, OrderStatus.DECLINED),
            StateMachine.allowedTargets(OrderStatus.NEW),
        )
        assertEquals(setOf(OrderStatus.RESCHEDULED, OrderStatus.CANCELLED), StateMachine.allowedTargets(OrderStatus.ACCEPTED))
        assertEquals(setOf(OrderStatus.ACCEPTED, OrderStatus.CANCELLED), StateMachine.allowedTargets(OrderStatus.RESCHEDULED))
        assertEquals(emptySet<OrderStatus>(), StateMachine.allowedTargets(OrderStatus.CANCELLED))
        assertEquals(emptySet<OrderStatus>(), StateMachine.allowedTargets(OrderStatus.DECLINED))
    }

    @Test
    fun `complete legal-edge set is exactly the seven table checkmarks`() {
        val legal = buildSet {
            for (from in OrderStatus.entries) {
                for (to in OrderStatus.entries) {
                    if (StateMachine.isAllowed(from, to)) add("$from->$to")
                }
            }
        }
        assertEquals(
            setOf(
                "NEW->ACCEPTED", "NEW->CANCELLED", "NEW->DECLINED",
                "ACCEPTED->RESCHEDULED", "ACCEPTED->CANCELLED",
                "RESCHEDULED->ACCEPTED", "RESCHEDULED->CANCELLED",
            ),
            legal,
        )
    }
}
