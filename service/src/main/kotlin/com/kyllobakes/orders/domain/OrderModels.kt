package com.kyllobakes.orders.domain

import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/**
 * Business states from `docs/order-api.md` §5. Wire values match the
 * `chk_status` CHECK in `docs/order-schema.md` §2.2 exactly.
 */
enum class OrderStatus(val wire: String) {
    NEW("new"),
    ACCEPTED("accepted"),
    RESCHEDULED("rescheduled"),
    CANCELLED("cancelled"),
    DECLINED("declined"),
    ;

    companion object {
        fun fromWire(value: String): OrderStatus? = entries.firstOrNull { it.wire == value }
    }
}

/**
 * Calendar side-effect state supporting the option-B acceptance policy
 * (`docs/decisions.md` 2026-12-15): acceptance commits immediately and the
 * event is reconciled asynchronously. Wire values match
 * `chk_calendar_sync_state` in `docs/order-schema.md` §2.2.
 */
enum class CalendarSyncState(val wire: String) {
    NONE("none"),
    PENDING("pending"),
    SYNCED("synced"),
    FAILED("failed"),
    ;

    companion object {
        fun fromWire(value: String): CalendarSyncState? = entries.firstOrNull { it.wire == value }
    }
}

/**
 * The Order Request aggregate (`docs/order-api.md` §3). Free-text product
 * fields are deliberate: the menu is not owner-confirmed as a catalogue yet.
 */
data class OrderRequest(
    val id: UUID,
    val status: OrderStatus,
    val contactName: String,
    val replyEmail: String?,
    val replyPhone: String?,
    val neededDate: LocalDate,
    val productSummary: String,
    val flavorPreferences: String?,
    val designNotes: String?,
    val clientRef: UUID?,
    val calendarEventId: String?,
    val calendarSyncState: CalendarSyncState,
    val createdAt: Instant,
    val updatedAt: Instant,
    val statusChangedAt: Instant?,
) {
    /** A calendar event is expected for this order (an acceptance happened). */
    val eventExpected: Boolean
        get() = status == OrderStatus.ACCEPTED || status == OrderStatus.RESCHEDULED ||
            (status == OrderStatus.CANCELLED && calendarEventId != null)
}

/** One append-only row of `orders.order_status_audit` (`order-schema.md` §2.3). */
data class StatusAuditEntry(
    val orderRequestId: UUID,
    val fromStatus: OrderStatus?,
    val toStatus: OrderStatus,
    val changedBy: String,
    val note: String?,
    val calendarEventId: String?,
    val changedAt: Instant,
)
