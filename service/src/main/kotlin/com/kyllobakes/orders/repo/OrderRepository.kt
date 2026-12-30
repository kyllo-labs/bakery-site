package com.kyllobakes.orders.repo

import com.kyllobakes.orders.domain.CalendarSyncState
import com.kyllobakes.orders.domain.OrderRequest
import com.kyllobakes.orders.domain.OrderStatus
import com.kyllobakes.orders.domain.StatusAuditEntry
import java.util.UUID

/** A page of owner-visible list results (`order-api.md` §4.2). */
data class OrderPage(val items: List<OrderRequest>, val total: Int)

/**
 * Persistence boundary (`service-scaffold-plan.md` §3). Implementations:
 * in-memory (default dev/tests, zero infrastructure) and JDBC/PostgreSQL.
 */
interface OrderRepository {
    /**
     * Insert a new order. Returns `false` when the unique `client_ref`
     * constraint rejects the row (concurrent idempotent replay).
     */
    fun insert(order: OrderRequest): Boolean

    fun findById(id: UUID): OrderRequest?

    fun findByClientRef(clientRef: UUID): OrderRequest?

    /** Newest first, optionally filtered by status (`ix_order_request_status_created`). */
    fun list(status: OrderStatus?, page: Int, size: Int): OrderPage

    /** Replace the mutable state of an existing order by id. */
    fun update(order: OrderRequest)

    /**
     * Atomically apply an owner transition: the state change and its audit
     * row land in ONE transaction (`order-api.md` §5 — every transition
     * writes an audit record; neither write may persist without the other).
     */
    fun applyTransition(order: OrderRequest, audit: StatusAuditEntry)

    /**
     * Set only the calendar tracking columns after a provider call. When
     * [expectStatus] is given the write is a compare-and-set: it applies
     * only while the row still carries that status, so a stale write from a
     * slow provider callback can never resurrect tracking on an order that
     * moved on (e.g. a late cancel — `decisions.md` option-B condition 3).
     * Returns whether the write applied (false = skipped or unknown id).
     */
    fun updateCalendarTracking(
        id: UUID,
        calendarEventId: String?,
        calendarSyncState: CalendarSyncState,
        expectStatus: OrderStatus? = null,
    ): Boolean

    /**
     * Atomically apply a calendar-tracking outcome AND append its audit row
     * in ONE transaction (`order-api.md` §5: every status change writes an
     * audit record; `order-schema.md` §2.3 records calendar-reconciliation
     * outcomes). The [expectStatus] plus the SQL-side guard
     * `calendar_sync_state = 'pending'` make this a CAS: a stale write over
     * a moved row applies nothing and audits nothing. Used for the retry-
     * exhaustion `pending → failed`; returns whether it applied.
     */
    fun markSyncFailedWithAudit(
        id: UUID,
        calendarEventId: String?,
        expectStatus: OrderStatus,
        entry: StatusAuditEntry,
    ): Boolean

    /** Orders whose calendar mirror still needs work (`calendar_sync_state = 'pending'`). */
    fun findPendingCalendarSync(limit: Int): List<OrderRequest>

    /** Append-only audit row (`orders.order_status_audit`). */
    fun appendAudit(entry: StatusAuditEntry)

    /** Test/disposable helper: all audit rows for an order, in insertion order. */
    fun auditFor(orderRequestId: UUID): List<StatusAuditEntry>
}
