package com.kyllobakes.orders.repo

import com.kyllobakes.orders.domain.CalendarSyncState
import com.kyllobakes.orders.domain.OrderRequest
import com.kyllobakes.orders.domain.OrderStatus
import com.kyllobakes.orders.domain.StatusAuditEntry
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Zero-infrastructure repository for dev runs and tests
 * (`service-scaffold-plan.md` §5). Semantics mirror the PostgreSQL contract:
 * unique `client_ref`, newest-first listing, append-only audit.
 */
class InMemoryOrderRepository : OrderRepository {

    private val orders = ConcurrentHashMap<UUID, OrderRequest>()
    private val byClientRef = ConcurrentHashMap<UUID, UUID>()
    private val audit = ConcurrentHashMap<UUID, MutableList<StatusAuditEntry>>()
    private val auditMutex = Any()
    private val auditSequence = AtomicLong(0)

    override fun insert(order: OrderRequest): Boolean {
        if (orders.putIfAbsent(order.id, order) != null) return false
        val ref = order.clientRef ?: return true
        // Mirror the partial unique index: one order per non-null client_ref.
        if (byClientRef.putIfAbsent(ref, order.id) != null) {
            orders.remove(order.id)
            return false
        }
        return true
    }

    override fun findById(id: UUID): OrderRequest? = orders[id]

    override fun findByClientRef(clientRef: UUID): OrderRequest? =
        byClientRef[clientRef]?.let { orders[it] }

    override fun list(status: OrderStatus?, page: Int, size: Int): OrderPage {
        val filtered = orders.values
            .filter { status == null || it.status == status }
            .sortedWith(compareByDescending<OrderRequest> { it.createdAt }.thenByDescending { it.id })
        return OrderPage(
            items = filtered.drop(page * size).take(size),
            total = filtered.size,
        )
    }

    override fun update(order: OrderRequest) {
        require(orders.containsKey(order.id)) { "unknown order id" }
        orders[order.id] = order
    }

    /** Atomic here too: state change + audit row under one lock (order-api.md §5). */
    override fun applyTransition(order: OrderRequest, audit: StatusAuditEntry) {
        synchronized(auditMutex) { // reentrant; appendAudit takes the same lock
            update(order)
            appendAudit(audit)
        }
    }

    override fun markSyncFailedWithAudit(
        id: UUID,
        calendarEventId: String?,
        expectStatus: OrderStatus,
        entry: StatusAuditEntry,
    ): Boolean =
        synchronized(auditMutex) {
            val applied = updateCalendarTracking(id, calendarEventId, CalendarSyncState.FAILED, expectStatus)
            if (applied) appendAudit(entry)
            applied
        }

    override fun updateCalendarTracking(
        id: UUID,
        calendarEventId: String?,
        calendarSyncState: CalendarSyncState,
        expectStatus: OrderStatus?,
    ): Boolean {
        val current = orders[id] ?: return false
        if (expectStatus != null && current.status != expectStatus) return false
        orders[id] = current.copy(
            calendarEventId = calendarEventId ?: current.calendarEventId,
            calendarSyncState = calendarSyncState,
        )
        return true
    }

    override fun findPendingCalendarSync(limit: Int): List<OrderRequest> =
        orders.values.filter { it.calendarSyncState == CalendarSyncState.PENDING }
            .sortedBy { it.updatedAt }
            .take(limit)

    override fun appendAudit(entry: StatusAuditEntry) {
        synchronized(auditMutex) {
            auditSequence.incrementAndGet()
            audit.computeIfAbsent(entry.orderRequestId) { mutableListOf() }.add(entry)
        }
    }

    override fun auditFor(orderRequestId: UUID): List<StatusAuditEntry> =
        synchronized(auditMutex) { audit[orderRequestId]?.toList() ?: emptyList() }
}
