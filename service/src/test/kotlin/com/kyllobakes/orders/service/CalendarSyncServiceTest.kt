package com.kyllobakes.orders.service

import com.kyllobakes.orders.TestApp
import com.kyllobakes.orders.TestClock
import com.kyllobakes.orders.api.AppServices
import com.kyllobakes.orders.api.SubmitCommand
import com.kyllobakes.orders.domain.CalendarSyncState
import com.kyllobakes.orders.domain.OrderStatus
import com.kyllobakes.orders.domain.StatusAuditEntry
import com.kyllobakes.orders.ports.CalendarEventSpec
import com.kyllobakes.orders.ports.CalendarGateway
import com.kyllobakes.orders.ports.FakeAlertSender
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class CalendarSyncServiceTest {

    private val app = TestApp()
    private val service get() = app.services.orderService
    private val sync get() = app.services.syncService
    private val repo get() = app.repository
    private val gateway get() = app.gateway

    private fun acceptedOrder(): java.util.UUID {
        val cmd = SubmitCommand(
            contactName = "Synthetic Tester",
            replyEmail = "synthetic@example.invalid",
            replyPhone = null,
            neededDate = LocalDate.parse(TestClock.todayPt).plusDays(7),
            productSummary = "Sync test order",
            flavorPreferences = null,
            designNotes = null,
            clientRef = UUID.randomUUID(),
        )
        val order = service.submit(cmd).order
        service.transition(order.id, OrderStatus.ACCEPTED, null, null)
        return order.id
    }

    @Test
    fun `reconcile creates exactly one event keyed by the order id`() {
        val id = acceptedOrder()
        assertEquals(1, sync.reconcileOnce())
        val order = repo.findById(id)!!
        assertEquals(CalendarSyncState.SYNCED, order.calendarSyncState)
        assertNotNull(order.calendarEventId)
        assertEquals(sync.externalKey(id), gateway.externalKeyOf(order.calendarEventId!!))
        // Second pass has nothing to do (create-once).
        assertEquals(0, sync.reconcileOnce())
        assertEquals(1, gateway.eventCount())
    }

    @Test
    fun `crash between create and store id reconciles via the stable external key`() {
        val id = acceptedOrder()
        // Provider created the event but the id was never stored (simulated by
        // pre-creating through the gateway, then leaving sync pending).
        gateway.create(sync.externalKey(id), sync.specFor(repo.findById(id)!!))
        assertEquals(1, sync.reconcileOnce())
        val order = repo.findById(id)!!
        assertEquals(CalendarSyncState.SYNCED, order.calendarSyncState)
        assertEquals(1, gateway.eventCount()) // no duplicate event
    }

    @Test
    fun `event times compose in Pacific Time and are DST aware`() {
        val id = acceptedOrder()
        val needed = repo.findById(id)!!.neededDate
        sync.reconcileOnce()
        val order = repo.findById(id)!!
        val spec = sync.specFor(order)
        val pt = ZoneId.of("America/Los_Angeles")
        // Default wall clock 10:00 PT on the needed date, DST-aware.
        assertEquals(needed, spec.start.atZone(pt).toLocalDate())
        assertEquals(10, spec.start.atZone(pt).toLocalTime().hour)
        // A DST boundary date (2026-03-08 is the PT spring-forward day) still
        // starts at 10:00 local time, now at the -07:00 (PDT) offset.
        val dst = LocalDate.of(2026, 3, 8)
        val dstSpec = sync.specFor(order.copy(neededDate = dst))
        assertEquals(10, dstSpec.start.atZone(pt).toLocalTime().hour)
        assertEquals(java.time.ZoneOffset.ofHours(-7), dstSpec.start.atZone(pt).offset)
    }

    @Test
    fun `transient failure stays pending then retries to success`() {
        val id = acceptedOrder()
        gateway.scriptedFailures = 1
        assertEquals(0, sync.reconcileOnce())
        assertEquals(CalendarSyncState.PENDING, repo.findById(id)!!.calendarSyncState)
        assertEquals(1, sync.reconcileOnce())
        assertEquals(CalendarSyncState.SYNCED, repo.findById(id)!!.calendarSyncState)
    }

    @Test
    fun `retry exhaustion marks visible failed state`() {
        val id = acceptedOrder()
        gateway.scriptedFailures = 5 // >= SYNC_MAX_ATTEMPTS default (5)
        repeat(5) { sync.reconcileOnce() }
        assertEquals(CalendarSyncState.FAILED, repo.findById(id)!!.calendarSyncState)
        // failed rows are NOT picked up automatically (manual retry required).
        assertEquals(0, sync.reconcileOnce())
        assertEquals(CalendarSyncState.FAILED, repo.findById(id)!!.calendarSyncState)
    }

    @Test
    fun `failed transition writes an audit record and a stale failure write audits nothing`() {
        // order-api.md §5: every status change — including the system-written
        // pending→failed — has an audit row. CAS guard: over a moved row,
        // neither the state nor the audit may land.
        val id = acceptedOrder()
        gateway.scriptedFailures = 5
        repeat(5) { sync.reconcileOnce() }
        val order = repo.findById(id)!!
        assertEquals(CalendarSyncState.FAILED, order.calendarSyncState)
        val audit = repo.auditFor(id)
        assertEquals(2, audit.size) // accept + failure outcome
        val failure = audit.last()
        assertEquals("calendar-sync", failure.changedBy)
        assertTrue((failure.note ?: "").contains("failed after"))
        assertEquals(order.calendarEventId, failure.calendarEventId)
        // Stale guard: same order id but a status it no longer carries.
        val applied = repo.markSyncFailedWithAudit(
            id, null, OrderStatus.NEW,
            StatusAuditEntry(id, OrderStatus.NEW, OrderStatus.NEW, "stale-probe", null, null, java.time.Instant.now()),
        )
        assertEquals(false, applied)
        assertEquals(2, repo.auditFor(id).size) // no audit row for a skipped write
    }

    @Test
    fun `event text carries no customer PII`() {
        val id = acceptedOrder()
        sync.reconcileOnce()
        val spec = sync.specFor(repo.findById(id)!!)
        val text = spec.summary + spec.description
        assertTrue("Synthetic Tester" !in text)
        assertTrue("synthetic@example.invalid" !in text)
    }

    @Test
    fun `a late cancel during an in-flight create leaves no live event on the cancelled order`() {
        // Reproduces the verified race (decisions.md option-B condition 3):
        // accept -> pending; the reconciler snapshots the order and enters
        // gateway.create; the owner cancels while create is held open (no
        // event id exists yet, so the row's sync state drops to NONE); create
        // then completes. The completed create must NOT clobber the row into
        // SYNCED with a LIVE calendar event for a cancelled order.
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val blocking = object : CalendarGateway by app.gateway {
            override fun create(externalKey: String, spec: CalendarEventSpec): String {
                entered.countDown()
                check(release.await(10, TimeUnit.SECONDS)) { "test never released create" }
                return app.gateway.create(externalKey, spec)
            }
        }
        val wired = AppServices(app.config, app.repository, FakeAlertSender(), blocking, TestClock.clock)

        val cmd = SubmitCommand(
            contactName = "Synthetic Tester",
            replyEmail = "synthetic@example.invalid",
            replyPhone = null,
            neededDate = LocalDate.parse(TestClock.todayPt).plusDays(7),
            productSummary = "Race test order",
            flavorPreferences = null,
            designNotes = null,
            clientRef = UUID.randomUUID(),
        )
        val order = wired.orderService.submit(cmd).order
        wired.orderService.transition(order.id, OrderStatus.ACCEPTED, null, null)

        val worker = thread(start = true) { wired.syncService.reconcileOnce() }
        check(entered.await(10, TimeUnit.SECONDS)) { "reconciler never reached gateway.create" }

        // Owner cancels mid-create: no event id yet -> sync state NONE.
        wired.orderService.transition(order.id, OrderStatus.CANCELLED, "called off", null)
        release.countDown()
        worker.join(TimeUnit.SECONDS.toMillis(10))
        check(!worker.isAlive) { "reconciler did not finish" }

        val final = repo.findById(order.id)!!
        assertEquals(OrderStatus.CANCELLED, final.status)
        // The invariant: the final state must NOT be SYNCED with a live event.
        val liveEvent = final.calendarEventId != null && gateway.isCancelled(final.calendarEventId!!) != true
        assertTrue(
            !(final.calendarSyncState == CalendarSyncState.SYNCED && liveEvent),
            "cancelled order ended SYNCED with a live calendar event",
        )
        // Stronger: whatever event the in-flight create made was marked cancelled.
        if (final.calendarEventId != null) {
            assertEquals(true, gateway.isCancelled(final.calendarEventId!!))
        }
        assertEquals(1, gateway.eventCount())
    }
}
