package com.kyllobakes.orders.service

import com.kyllobakes.orders.TestApp
import com.kyllobakes.orders.TestClock
import com.kyllobakes.orders.api.ApiFailure
import com.kyllobakes.orders.api.SubmitCommand
import com.kyllobakes.orders.domain.CalendarSyncState
import com.kyllobakes.orders.domain.OrderStatus
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.util.UUID

class OrderServiceTest {

    private val app = TestApp()
    private val service get() = app.services.orderService
    private val repo get() = app.repository
    private val gateway get() = app.gateway

    private fun command(ref: UUID = UUID.randomUUID()) = SubmitCommand(
        contactName = "Synthetic Tester",
        replyEmail = "synthetic@example.invalid",
        replyPhone = null,
        neededDate = LocalDate.parse(TestClock.todayPt).plusDays(7),
        productSummary = "Scaffold test order",
        flavorPreferences = null,
        designNotes = null,
        clientRef = ref,
    )

    @Test
    fun `submit stores new with sync state none`() {
        val result = service.submit(command())
        assertTrue(result.created)
        assertEquals(OrderStatus.NEW, result.order.status)
        assertEquals(CalendarSyncState.NONE, result.order.calendarSyncState)
        assertNull(result.order.calendarEventId)
        assertNotNull(repo.findById(result.order.id))
    }

    @Test
    fun `repeated clientRef replays without storing a second request`() {
        val ref = UUID.randomUUID()
        val first = service.submit(command(ref))
        val second = service.submit(command(ref))
        assertEquals(false, second.created)
        assertEquals(first.order.id, second.order.id)
        assertEquals(1, repo.list(null, 0, 10).total)
    }

    @Test
    fun `accept commits immediately with pending sync (option B)`() {
        val order = service.submit(command()).order
        val accepted = service.transition(order.id, OrderStatus.ACCEPTED, "ok", null)
        assertEquals(OrderStatus.ACCEPTED, accepted.status)
        // Committed *before* any provider call; the reconciler finishes later.
        assertEquals(CalendarSyncState.PENDING, accepted.calendarSyncState)
        assertEquals(0, gateway.eventCount())
        assertEquals(1, repo.auditFor(order.id).size)
        assertEquals(OrderStatus.NEW, repo.auditFor(order.id).single().fromStatus)
    }

    @Test
    fun `illegal transition yields conflict naming current state and allowed targets`() {
        val order = service.submit(command()).order
        val failure = assertThrows(ApiFailure::class.java) {
            service.transition(order.id, OrderStatus.RESCHEDULED, null, LocalDate.parse(TestClock.todayPt).plusDays(9))
        }
        assertEquals(409, failure.httpStatus)
        assertEquals("conflict", failure.code)
        assertEquals("new", failure.transition?.current)
        assertEquals(listOf("accepted", "cancelled", "declined"), failure.transition?.allowed)
    }

    @Test
    fun `unknown id yields not found`() {
        val failure = assertThrows(ApiFailure::class.java) {
            service.transition(UUID.randomUUID(), OrderStatus.ACCEPTED, null, null)
        }
        assertEquals(404, failure.httpStatus)
    }

    @Test
    fun `declining an accepted order is refused (footnote 2)`() {
        val order = service.submit(command()).order
        service.transition(order.id, OrderStatus.ACCEPTED, null, null)
        assertThrows(ApiFailure::class.java) {
            service.transition(order.id, OrderStatus.DECLINED, "changed mind", null)
        }
    }

    @Test
    fun `reschedule requires newNeededDate and updates the stored date`() {
        val order = service.submit(command()).order
        service.transition(order.id, OrderStatus.ACCEPTED, null, null)
        val missing = assertThrows(ApiFailure::class.java) {
            service.transition(order.id, OrderStatus.RESCHEDULED, "move it", null)
        }
        assertEquals(400, missing.httpStatus)
        assertEquals("newNeededDate", missing.fields.single().field)

        val newDate = LocalDate.parse(TestClock.todayPt).plusDays(14)
        val rescheduled = service.transition(order.id, OrderStatus.RESCHEDULED, "move it", newDate)
        assertEquals(newDate, rescheduled.neededDate)
        assertEquals(OrderStatus.RESCHEDULED, rescheduled.status)
        assertEquals(2, repo.auditFor(order.id).size)
    }

    @Test
    fun `reschedule rejects past and out-of-horizon dates`() {
        val order = service.submit(command()).order
        service.transition(order.id, OrderStatus.ACCEPTED, null, null)
        val past = assertThrows(ApiFailure::class.java) {
            service.transition(order.id, OrderStatus.RESCHEDULED, null, LocalDate.parse(TestClock.todayPt).minusDays(1))
        }
        assertEquals("must_be_future_pt", past.fields.single().issue)
        val far = assertThrows(ApiFailure::class.java) {
            service.transition(order.id, OrderStatus.RESCHEDULED, null, LocalDate.parse(TestClock.todayPt).plusDays(400))
        }
        assertEquals("beyond_horizon", far.fields.single().issue)
    }

    @Test
    fun `new to cancelled is a silent close with no calendar intent`() {
        val order = service.submit(command()).order
        val cancelled = service.transition(order.id, OrderStatus.CANCELLED, "withdrew", null)
        assertEquals(CalendarSyncState.NONE, cancelled.calendarSyncState)
        assertNull(cancelled.calendarEventId)
        app.services.syncService.reconcileOnce()
        assertEquals(0, gateway.eventCount())
    }

    @Test
    fun `declined has no calendar effect`() {
        val order = service.submit(command()).order
        service.transition(order.id, OrderStatus.DECLINED, "capacity", null)
        app.services.syncService.reconcileOnce()
        assertEquals(0, gateway.eventCount())
    }

    @Test
    fun `pending reschedule updates stored intent only and reconciler creates with latest date`() {
        val order = service.submit(command()).order
        service.transition(order.id, OrderStatus.ACCEPTED, null, null) // pending, no event yet
        val newDate = LocalDate.parse(TestClock.todayPt).plusDays(21)
        service.transition(order.id, OrderStatus.RESCHEDULED, "move", newDate) // decision condition 3
        assertEquals(0, gateway.eventCount()) // nothing patched — there is no event yet
        app.services.syncService.reconcileOnce() // reconciler finally creates
        val synced = repo.findById(order.id)!!
        assertEquals(CalendarSyncState.SYNCED, synced.calendarSyncState)
        assertNotNull(synced.calendarEventId)
        val spec = gateway.let { synced.calendarEventId }
        assertNotNull(spec)
        // The created event carries the *latest* needed date:
        val createdDay = app.services.syncService.let { s ->
            s.eventDate(s.specFor(synced))
        }
        assertEquals(newDate, createdDay)
    }

    @Test
    fun `re-accept from rescheduled patches the same event (no duplicate creation)`() {
        val order = service.submit(command()).order
        service.transition(order.id, OrderStatus.ACCEPTED, null, null)
        app.services.syncService.reconcileOnce()
        val eventId = repo.findById(order.id)!!.calendarEventId!!
        val newDate = LocalDate.parse(TestClock.todayPt).plusDays(11)
        service.transition(order.id, OrderStatus.RESCHEDULED, null, newDate)
        app.services.syncService.reconcileOnce()
        service.transition(order.id, OrderStatus.ACCEPTED, "confirmed", null)
        app.services.syncService.reconcileOnce()
        val after = repo.findById(order.id)!!
        assertEquals(eventId, after.calendarEventId) // same tracked event
        assertEquals(1, gateway.eventCount()) // still exactly one event
        assertEquals(CalendarSyncState.SYNCED, after.calendarSyncState)
    }

    @Test
    fun `cancelled with tracked event marks the same event`() {
        val order = service.submit(command()).order
        service.transition(order.id, OrderStatus.ACCEPTED, null, null)
        app.services.syncService.reconcileOnce()
        val eventId = repo.findById(order.id)!!.calendarEventId!!
        service.transition(order.id, OrderStatus.CANCELLED, "called off", null)
        assertEquals(CalendarSyncState.PENDING, repo.findById(order.id)!!.calendarSyncState)
        app.services.syncService.reconcileOnce()
        assertEquals(CalendarSyncState.SYNCED, repo.findById(order.id)!!.calendarSyncState)
        assertTrue(gateway.isCancelled(eventId) == true)
        assertEquals(eventId, repo.findById(order.id)!!.calendarEventId) // id retained for audit
    }

    @Test
    fun `sync failures exhaust to visible failed state then manual retry recovers`() {
        val order = service.submit(command()).order
        service.transition(order.id, OrderStatus.ACCEPTED, null, null)
        gateway.scriptedFailures = 5 // >= SYNC_MAX_ATTEMPTS (default 5)
        repeat(6) { app.services.syncService.reconcileOnce() }
        assertEquals(CalendarSyncState.FAILED, repo.findById(order.id)!!.calendarSyncState)

        val retried = service.retryCalendarSync(order.id)
        assertEquals(CalendarSyncState.PENDING, retried.calendarSyncState)
        app.services.syncService.reconcileOnce()
        val synced = repo.findById(order.id)!!
        assertEquals(CalendarSyncState.SYNCED, synced.calendarSyncState)
        assertNotNull(synced.calendarEventId)
    }

    @Test
    fun `retry on synced order is a conflict`() {
        val order = service.submit(command()).order
        service.transition(order.id, OrderStatus.ACCEPTED, null, null)
        app.services.syncService.reconcileOnce()
        val failure = assertThrows(ApiFailure::class.java) { service.retryCalendarSync(order.id) }
        assertEquals(409, failure.httpStatus)
    }

    @Test
    fun `re-accepting a failed mirror re-opens the retry instead of hiding FAILED`() {
        // A state change must not silently clear the visible failed badge:
        // rescheduled→accepted while FAILED moves back to pending so the
        // reconciler picks it up again (decisions.md condition 1).
        val order = service.submit(command()).order
        service.transition(order.id, OrderStatus.ACCEPTED, null, null)
        gateway.scriptedFailures = 5
        repeat(5) { app.services.syncService.reconcileOnce() }
        assertEquals(CalendarSyncState.FAILED, repo.findById(order.id)!!.calendarSyncState)

        val newDate = LocalDate.parse(TestClock.todayPt).plusDays(20)
        service.transition(order.id, OrderStatus.RESCHEDULED, "move", newDate)
        assertEquals(CalendarSyncState.FAILED, repo.findById(order.id)!!.calendarSyncState) // intent-only update
        val reaccepted = service.transition(order.id, OrderStatus.ACCEPTED, "confirmed", null)
        assertEquals(CalendarSyncState.PENDING, reaccepted.calendarSyncState)
        assertEquals(1, app.services.syncService.reconcileOnce())
        assertEquals(CalendarSyncState.SYNCED, repo.findById(order.id)!!.calendarSyncState)
    }

    @Test
    fun `every transition appends audit rows with snapshots`() {
        val order = service.submit(command()).order
        service.transition(order.id, OrderStatus.ACCEPTED, "yes", null)
        service.transition(order.id, OrderStatus.RESCHEDULED, "move", LocalDate.parse(TestClock.todayPt).plusDays(30))
        service.transition(order.id, OrderStatus.CANCELLED, "done", null)
        val audit = repo.auditFor(order.id)
        assertEquals(
            listOf<Pair<OrderStatus?, OrderStatus>>(
                OrderStatus.NEW to OrderStatus.ACCEPTED,
                OrderStatus.ACCEPTED to OrderStatus.RESCHEDULED,
                OrderStatus.RESCHEDULED to OrderStatus.CANCELLED,
            ),
            audit.map { it.fromStatus to it.toStatus },
        )
        assertEquals(TestClock.nowUtc, audit.first().changedAt)
        assertTrue(audit.all { it.changedBy == "owner-api" })
    }
}
