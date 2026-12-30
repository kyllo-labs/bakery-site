package com.kyllobakes.orders.service

import com.kyllobakes.orders.api.ApiFailure
import com.kyllobakes.orders.api.ErrorCodes
import com.kyllobakes.orders.api.FieldIssue
import com.kyllobakes.orders.api.SubmitCommand
import com.kyllobakes.orders.api.TransitionConflict
import com.kyllobakes.orders.config.AppConfig
import com.kyllobakes.orders.domain.CalendarSyncState
import com.kyllobakes.orders.domain.OrderRequest
import com.kyllobakes.orders.domain.OrderStatus
import com.kyllobakes.orders.domain.StateMachine
import com.kyllobakes.orders.domain.StatusAuditEntry
import com.kyllobakes.orders.domain.Uuid7
import com.kyllobakes.orders.ports.AlertSender
import com.kyllobakes.orders.repo.OrderPage
import com.kyllobakes.orders.repo.OrderRepository
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/** Outcome of a guest submit: either a fresh store or an idempotent replay. */
data class SubmissionResult(val created: Boolean, val order: OrderRequest)

/**
 * The application service behind the order-intake contract. Calendar
 * side-effects follow **option B** (`docs/decisions.md` 2026-12-15):
 * acceptance commits immediately with `calendar_sync_state='pending'`; the
 * reconciler in [CalendarSyncService] creates/patches the event asynchronously.
 */
class OrderService(
    private val repository: OrderRepository,
    private val alertSender: AlertSender,
    private val syncService: CalendarSyncService,
    private val config: AppConfig,
    private val now: () -> Instant,
) {
    /** Idempotent submit (`order-api.md` §4.3): a repeated clientRef replays the original. */
    fun submit(command: SubmitCommand): SubmissionResult {
        repository.findByClientRef(command.clientRef)?.let {
            return SubmissionResult(created = false, order = it)
        }
        val createdAt = now()
        val order = OrderRequest(
            id = Uuid7.next(createdAt.toEpochMilli()),
            status = OrderStatus.NEW,
            contactName = command.contactName,
            replyEmail = command.replyEmail,
            replyPhone = command.replyPhone,
            neededDate = command.neededDate,
            productSummary = command.productSummary,
            flavorPreferences = command.flavorPreferences,
            designNotes = command.designNotes,
            clientRef = command.clientRef,
            calendarEventId = null,
            calendarSyncState = CalendarSyncState.NONE,
            createdAt = createdAt,
            updatedAt = createdAt,
            statusChangedAt = null,
        )
        if (!repository.insert(order)) {
            // Lost a race against a concurrent identical clientRef: replay it.
            val existing = repository.findByClientRef(command.clientRef)
                ?: throw ApiFailure(500, ErrorCodes.INTERNAL_ERROR, "Submission could not be stored.")
            return SubmissionResult(created = false, order = existing)
        }
        runCatching { alertSender.orderReceived(order.id, order.neededDate) }
            .onFailure { /* an alert failure must never lose a stored request */ }
        return SubmissionResult(created = true, order = order)
    }

    fun list(status: OrderStatus?, page: Int, size: Int): OrderPage =
        repository.list(status, page, size)

    fun detail(id: UUID): OrderRequest =
        repository.findById(id) ?: throw notFound()

    /**
     * Owner transition (`order-api.md` §4.2/§5 + option B). The state change
     * and its audit row are written through [OrderRepository.applyTransition]
     * as ONE transaction — a transition can never persist without its audit
     * record; the calendar mirror is handled by [syncService].
     */
    fun transition(id: UUID, to: OrderStatus, note: String?, newNeededDate: LocalDate?): OrderRequest {
        val order = repository.findById(id) ?: throw notFound()
        if (!StateMachine.isAllowed(order.status, to)) {
            throw ApiFailure(
                httpStatus = 409,
                code = ErrorCodes.CONFLICT,
                message = "Transition from '${order.status.wire}' to '${to.wire}' is not allowed.",
                transition = TransitionConflict(
                    current = order.status.wire,
                    allowed = StateMachine.allowedTargets(order.status).map { it.wire }.sorted(),
                ),
            )
        }
        if (to == OrderStatus.RESCHEDULED && newNeededDate == null) {
            // Scaffold decision: dedicated `newNeededDate` field (§4.2 offers note-vs-field).
            throw com.kyllobakes.orders.api.validationFailed(
                listOf(FieldIssue("newNeededDate", "required_for_rescheduled")),
            )
        }
        if (to != OrderStatus.RESCHEDULED && newNeededDate != null) {
            throw com.kyllobakes.orders.api.validationFailed(
                listOf(FieldIssue("newNeededDate", "only_for_rescheduled")),
            )
        }
        if (to == OrderStatus.RESCHEDULED) validateRescheduleDate(newNeededDate!!)
        if (to == OrderStatus.ACCEPTED && order.calendarSyncState == CalendarSyncState.FAILED) {
            // A failed calendar mirror must not hide behind a state change:
            // re-accepting re-opens the retry (otherwise FAILED persists with
            // status 'accepted' and no reconciler picks it up).
            syncService.resetAttempts(id)
        }

        val changedAt = now()
        val updated = order.copy(
            status = to,
            neededDate = newNeededDate ?: order.neededDate,
            calendarSyncState = nextSyncState(order, to),
            statusChangedAt = changedAt,
            updatedAt = changedAt,
        )
        repository.applyTransition(
            updated,
            StatusAuditEntry(
                orderRequestId = updated.id,
                fromStatus = order.status,
                toStatus = to,
                changedBy = OWNER_ACTOR,
                note = note,
                calendarEventId = updated.calendarEventId,
                changedAt = changedAt,
            ),
        )
        if (updated.calendarSyncState == CalendarSyncState.PENDING) syncService.wake()
        // Option B durability: the acceptance response must never claim a
        // mirror that is not actually tracked. If the async reconciler already
        // finished (or exhausted) between commit and response, report the
        // persisted truth instead of the stale in-memory PENDING.
        return if (updated.calendarSyncState == CalendarSyncState.PENDING) {
            requireNotNull(repository.findById(updated.id))
        } else {
            updated
        }
    }

    /**
     * Manual retry affordance for the `failed` state (decision conditions 1
     * in `decisions.md`). Also serves "retry now" while still `pending`.
     */
    fun retryCalendarSync(id: UUID): OrderRequest {
        val order = repository.findById(id) ?: throw notFound()
        if (order.calendarSyncState == CalendarSyncState.SYNCED) {
            throw ApiFailure(
                httpStatus = 409,
                code = ErrorCodes.CONFLICT,
                message = "The calendar event is already synced.",
                transition = TransitionConflict(order.calendarSyncState.wire, listOf("retry-not-applicable")),
            )
        }
        if (order.calendarSyncState == CalendarSyncState.NONE) {
            throw ApiFailure(
                httpStatus = 409,
                code = ErrorCodes.CONFLICT,
                message = "No calendar event is tracked for this order.",
                transition = TransitionConflict(order.calendarSyncState.wire, listOf("retry-not-applicable")),
            )
        }
        syncService.resetAttempts(id)
        if (order.calendarSyncState == CalendarSyncState.FAILED) {
            repository.updateCalendarTracking(id, order.calendarEventId, CalendarSyncState.PENDING)
        }
        syncService.wake()
        return requireNotNull(repository.findById(id))
    }

    /**
     * Sync-state transitions per `decisions.md`: transitions while
     * pending/failed update the stored intent only; the reconciler applies
     * the latest state when it finally creates.
     */
    private fun nextSyncState(order: OrderRequest, to: OrderStatus): CalendarSyncState = when {
        to == OrderStatus.ACCEPTED && order.status == OrderStatus.NEW -> CalendarSyncState.PENDING
        // Re-accepting a FAILED mirror re-opens the retry (manual-retry rule,
        // decisions.md condition 1); otherwise the row would sit 'accepted'
        // with a failed state no reconciler picks up.
        to == OrderStatus.ACCEPTED && order.calendarSyncState == CalendarSyncState.FAILED -> CalendarSyncState.PENDING
        to == OrderStatus.RESCHEDULED ->
            if (order.calendarSyncState == CalendarSyncState.SYNCED) CalendarSyncState.PENDING
            else order.calendarSyncState
        to == OrderStatus.CANCELLED ->
            if (order.calendarEventId != null) CalendarSyncState.PENDING else CalendarSyncState.NONE
        else -> order.calendarSyncState // declined and re-accept paths keep current state
    }

    private fun validateRescheduleDate(date: LocalDate) {
        val todayPt = LocalDate.now(config.businessZone)
        val issues = mutableListOf<FieldIssue>()
        if (date.isBefore(todayPt)) issues += FieldIssue("newNeededDate", "must_be_future_pt")
        if (date.isAfter(todayPt.plusDays(config.submitHorizonDays))) issues += FieldIssue("newNeededDate", "beyond_horizon")
        if (issues.isNotEmpty()) throw com.kyllobakes.orders.api.validationFailed(issues)
    }

    private fun notFound(): ApiFailure =
        ApiFailure(404, ErrorCodes.NOT_FOUND, "No order request exists with that id.")

    private companion object {
        const val OWNER_ACTOR = "owner-api"
    }
}
