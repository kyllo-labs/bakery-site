package com.kyllobakes.orders.service

import com.kyllobakes.orders.config.AppConfig
import com.kyllobakes.orders.domain.CalendarSyncState
import com.kyllobakes.orders.domain.OrderRequest
import com.kyllobakes.orders.domain.OrderStatus
import com.kyllobakes.orders.ports.CalendarEventSpec
import com.kyllobakes.orders.ports.CalendarGateway
import com.kyllobakes.orders.ports.CalendarProviderException
import com.kyllobakes.orders.domain.StatusAuditEntry
import com.kyllobakes.orders.repo.OrderRepository
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.slf4j.LoggerFactory

/**
 * The option-B reconciler (`docs/decisions.md` 2026-12-15): the order state
 * and the *intent* to have an event are persisted at acceptance; this loop
 * retries provider side-effects until `synced`, or moves the order to the
 * visible `failed` state after [AppConfig.syncMaxAttempts] attempts.
 *
 * Idempotency per `order-api.md` §6: a stable external key derived from the
 * order id makes create retry-safe; an existing stored `calendarEventId`
 * always means patch-the-same-event, never create.
 */
class CalendarSyncService(
    private val repository: OrderRepository,
    private val gateway: CalendarGateway,
    private val config: AppConfig,
) {
    private val log = LoggerFactory.getLogger(CalendarSyncService::class.java)
    private val attempts = ConcurrentHashMap<UUID, Int>() // KNOWN LIMITATION: per-process; persisting the count belongs to the real-adapter milestone (decisions.md 2026-12-18)
    private var scope: CoroutineScope? = null

    /** Start the periodic reconciler in [scope]; stops when the scope stops. */
    fun start(scope: CoroutineScope) {
        this.scope = scope
        scope.launch {
            while (isActive) {
                runCatching { reconcileOnce() }
                    .onFailure { log.warn("calendar reconcile tick failed: ${it.message}") }
                delay(config.syncRetryDelay.toMillis())
            }
        }
    }

    /** Nudge the loop to reconcile now after a transition made something pending. */
    fun wake() {
        scope?.launch {
            runCatching { reconcileOnce() }
                .onFailure { log.warn("calendar wake reconcile failed: ${it.message}") }
        }
    }

    /** One reconciliation pass over currently-pending orders. Returns count synced. */
    fun reconcileOnce(): Int {
        var synced = 0
        for (order in repository.findPendingCalendarSync(limit = 50)) {
            if (syncOne(order)) synced += 1
        }
        return synced
    }

    /** Manual retry affordance: clear the exhausted-attempt counter. */
    fun resetAttempts(orderId: UUID) {
        attempts.remove(orderId)
    }

    private fun syncOne(order: OrderRequest): Boolean {
        // Cancelled before an event ever existed: silent close, nothing to do.
        if (!order.eventExpected && order.calendarEventId == null) {
            // Guarded: if the order moved under this snapshot, skip the write.
            repository.updateCalendarTracking(order.id, null, CalendarSyncState.NONE, expectStatus = order.status)
            attempts.remove(order.id)
            return false
        }
        return try {
            val spec = specFor(order)
            val trackedId = order.calendarEventId
            val eventId: String
            if (trackedId != null) {
                if (order.status == OrderStatus.CANCELLED) gateway.markCancelled(trackedId)
                else gateway.patch(trackedId, spec)
                eventId = trackedId
            } else {
                // Create exactly once; the external key reconciles a crash
                // between "create" and "store id" (order-api.md §6).
                eventId = gateway.create(externalKey(order.id), spec)
            }
            persistProviderOutcome(order, eventId)
            attempts.remove(order.id)
            true
        } catch (_: CalendarProviderException) {
            val attempt = attempts.merge(order.id, 1) { a, b -> a + b } ?: 1
            if (attempt >= config.syncMaxAttempts) {
                attempts.remove(order.id)
                // Guarded CAS (status AND still-pending): never mark FAILED
                // over an order that moved on mid-call (e.g. a late cancel);
                // the next tick or a manual retry reconciles from the latest
                // intent. The state change and its audit record land in ONE
                // transaction — order-api.md §5 covers this system-written
                // status change too ("every transition writes an audit record").
                repository.markSyncFailedWithAudit(
                    order.id,
                    order.calendarEventId,
                    order.status,
                    StatusAuditEntry(
                        orderRequestId = order.id,
                        fromStatus = order.status,
                        toStatus = order.status,
                        changedBy = SYSTEM_ACTOR,
                        note = "calendar sync failed after $attempt attempts",
                        calendarEventId = order.calendarEventId,
                        changedAt = Instant.now(),
                    ),
                )
                log.warn("calendar sync for order {} moved to failed after {} attempts", order.id, attempt)
            } // else: stays pending; the next tick retries with the latest intent.
            false
        }
    }

    /**
     * Persist the outcome of a completed provider call. The order may have
     * moved underneath while the provider call was in flight — the verified
     * race: a late cancel lands during `gateway.create`, clearing pending
     * because no event id exists yet. A blind SYNCED write would then
     * resurrect tracking and leave a LIVE calendar event on a cancelled
     * order (`decisions.md` option-B condition 3), so re-read and reconcile
     * instead of overwriting:
     *
     * - now cancelled: the event we just touched must not stay live — mark
     *   it cancelled provider-side (idempotent) and record the id, landing
     *   on the same end state as the normal cancel-with-tracked-event path;
     * - otherwise: compare-and-set on the snapshot's status, so a concurrent
     *   transition is not clobbered by a stale write (a skipped write simply
     *   retries next tick with the latest intent).
     */
    private fun persistProviderOutcome(order: OrderRequest, eventId: String) {
        val current = repository.findById(order.id) ?: return
        if (current.status == OrderStatus.CANCELLED) {
            // Terminal state; safe to record without a status guard.
            if (current.calendarEventId != eventId) gateway.markCancelled(eventId)
            repository.updateCalendarTracking(order.id, eventId, CalendarSyncState.SYNCED)
            return
        }
        repository.updateCalendarTracking(order.id, eventId, CalendarSyncState.SYNCED, expectStatus = order.status)
    }

    /** Stable external key derived from the order id (create-once guard). */
    fun externalKey(orderId: UUID): String = "kyllo-bakes-order-$orderId"

    /**
     * Event composition per `order-schema.md` §4: the PT calendar date plus a
     * configured PT wall-clock time, DST-aware conversion to an instant.
     * Text is minimal PII: reference id + needed date only (`order-api.md` §7).
     */
    fun specFor(order: OrderRequest): CalendarEventSpec {
        val wallClock = LocalTime.parse(config.eventWallClockPt)
        val start = order.neededDate.atTime(wallClock).atZone(config.businessZone).toInstant()
        return CalendarEventSpec(
            summary = "Kyllo Bakes order ${order.id}",
            start = start,
            end = start.plus(Duration.ofHours(2)),
            description = "Order request ${order.id}; needed ${order.neededDate} (Pacific Time).",
        )
    }

    private companion object {
        const val SYSTEM_ACTOR = "calendar-sync"
    }

    /** Test helper: the persisted needed date composes the event day. */
    internal fun eventDate(spec: CalendarEventSpec): LocalDate =
        spec.start.atZone(config.businessZone).toLocalDate()
}
