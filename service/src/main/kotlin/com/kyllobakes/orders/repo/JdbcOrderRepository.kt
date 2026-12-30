package com.kyllobakes.orders.repo

import com.kyllobakes.orders.config.DbConfig
import com.kyllobakes.orders.domain.CalendarSyncState
import com.kyllobakes.orders.domain.OrderRequest
import com.kyllobakes.orders.domain.OrderStatus
import com.kyllobakes.orders.domain.StatusAuditEntry
import java.sql.Connection
import java.sql.DriverManager
import java.sql.ResultSet
import java.sql.SQLException
import java.sql.Timestamp
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/**
 * PostgreSQL-backed repository (`order-schema.md` contract; pgjdbc 42.7.15).
 * Used when `DB_URL`/`DB_USER`/`DB_PASSWORD` are configured; the default dev
 * run keeps [InMemoryOrderRepository] instead (zero infrastructure).
 *
 * Scaffold note: connections are opened per operation (no pool); a real
 * deployment adds pooling. Timestamps (`created_at`, `updated_at`,
 * `status_changed_at`) are authoritative in the database (`now()` defaults +
 * `trg_order_request_touch`), matching the schema doc.
 */
class JdbcOrderRepository(private val db: DbConfig) : OrderRepository {

    private fun open(): Connection = DriverManager.getConnection(db.url, db.user, db.password)

    override fun insert(order: OrderRequest): Boolean =
        try {
            open().use { c ->
                c.prepareStatement(
                    """
                    INSERT INTO orders.order_request
                      (id, status, contact_name, reply_email, reply_phone, needed_date,
                       product_summary, flavor_preferences, design_notes, client_ref,
                       calendar_event_id, calendar_sync_state, status_changed_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """.trimIndent(),
                ).use { ps ->
                    ps.setObject(1, order.id)
                    ps.setString(2, order.status.wire)
                    ps.setString(3, order.contactName)
                    ps.setString(4, order.replyEmail)
                    ps.setString(5, order.replyPhone)
                    ps.setObject(6, order.neededDate)
                    ps.setString(7, order.productSummary)
                    ps.setString(8, order.flavorPreferences)
                    ps.setString(9, order.designNotes)
                    ps.setObject(10, order.clientRef)
                    ps.setString(11, order.calendarEventId)
                    ps.setString(12, order.calendarSyncState.wire)
                    ps.setTimestamp(13, order.statusChangedAt?.let(Timestamp::from))
                    ps.executeUpdate()
                }
            }
            true
        } catch (e: SQLException) {
            if (e.sqlState == "23505") false else throw e
        }

    override fun findById(id: UUID): OrderRequest? =
        open().use { c ->
            c.prepareStatement(SEL + " WHERE id = ?").use { ps ->
                ps.setObject(1, id)
                ps.executeQuery().use { rs -> if (rs.next()) map(rs) else null }
            }
        }

    override fun findByClientRef(clientRef: UUID): OrderRequest? =
        open().use { c ->
            c.prepareStatement(SEL + " WHERE client_ref = ?").use { ps ->
                ps.setObject(1, clientRef)
                ps.executeQuery().use { rs -> if (rs.next()) map(rs) else null }
            }
        }

    override fun list(status: OrderStatus?, page: Int, size: Int): OrderPage =
        open().use { c ->
            val items = mutableListOf<OrderRequest>()
            c.prepareStatement(SEL + " WHERE (?::text IS NULL OR status = ?) ORDER BY created_at DESC, id DESC LIMIT ? OFFSET ?")
                .use { ps ->
                    ps.setString(1, status?.wire)
                    ps.setString(2, status?.wire)
                    ps.setInt(3, size)
                    ps.setInt(4, page * size)
                    ps.executeQuery().use { rs -> while (rs.next()) items += map(rs) }
                }
            val total = c.prepareStatement(
                "SELECT count(*) FROM orders.order_request WHERE (?::text IS NULL OR status = ?)",
            ).use { ps ->
                ps.setString(1, status?.wire)
                ps.setString(2, status?.wire)
                ps.executeQuery().use { rs ->
                    check(rs.next())
                    rs.getInt(1)
                }
            }
            OrderPage(items, total)
        }

    override fun update(order: OrderRequest) {
        open().use { c ->
            c.prepareStatement(ORDER_UPDATE_SQL).use { ps ->
                bindOrderUpdate(ps, order)
                check(ps.executeUpdate() == 1) { "unknown order id ${order.id}" }
            }
        }
    }

    /**
     * One transaction per transition (`order-api.md` §5): the state UPDATE
     * and the audit INSERT run on a SINGLE connection with autoCommit off
     * and commit only after the audit insert. A crash/failure between the
     * two can never persist a state change without its audit row.
     */
    override fun applyTransition(order: OrderRequest, audit: StatusAuditEntry) {
        val c = open()
        try {
            c.autoCommit = false
            c.prepareStatement(ORDER_UPDATE_SQL).use { ps ->
                bindOrderUpdate(ps, order)
                check(ps.executeUpdate() == 1) { "unknown order id ${order.id}" }
            }
            c.prepareStatement(AUDIT_INSERT_SQL).use { ps ->
                bindAuditInsert(ps, audit)
                ps.executeUpdate()
            }
            c.commit()
        } catch (e: Exception) {
            runCatching { c.rollback() }
            throw e
        } finally {
            c.close()
        }
    }

    override fun updateCalendarTracking(
        id: UUID,
        calendarEventId: String?,
        calendarSyncState: CalendarSyncState,
        expectStatus: OrderStatus?,
    ): Boolean =
        open().use { c ->
            c.prepareStatement(
                """
                UPDATE orders.order_request
                   SET calendar_event_id = COALESCE(?, calendar_event_id),
                       calendar_sync_state = ?
                 WHERE id = ?
                   AND (?::text IS NULL OR status = ?)
                """.trimIndent(),
            ).use { ps ->
                ps.setString(1, calendarEventId)
                ps.setString(2, calendarSyncState.wire)
                ps.setObject(3, id)
                ps.setString(4, expectStatus?.wire)
                ps.setString(5, expectStatus?.wire)
                ps.executeUpdate() == 1
            }
        }

    /**
     * Atomically apply a calendar-tracking outcome AND append its audit row
     * in ONE transaction, same contract as [applyTransition]: the guarded
     * UPDATE (`status = ? AND calendar_sync_state = 'pending'` — a CAS) and
     * the audit INSERT share ONE connection with commit only after the audit
     * insert. A guard miss applies nothing and audits nothing.
     */
    override fun markSyncFailedWithAudit(
        id: UUID,
        calendarEventId: String?,
        expectStatus: OrderStatus,
        entry: StatusAuditEntry,
    ): Boolean {
        val c = open()
        try {
            c.autoCommit = false
            val applied = c.prepareStatement(
                """
                UPDATE orders.order_request
                   SET calendar_event_id = COALESCE(?, calendar_event_id),
                       calendar_sync_state = 'failed'
                 WHERE id = ?
                   AND status = ?
                   AND calendar_sync_state = 'pending'
                """.trimIndent(),
            ).use { ps ->
                ps.setString(1, calendarEventId)
                ps.setObject(2, id)
                ps.setString(3, expectStatus.wire)
                ps.executeUpdate() == 1
            }
            if (applied) {
                c.prepareStatement(AUDIT_INSERT_SQL).use { ps ->
                    bindAuditInsert(ps, entry)
                    ps.executeUpdate()
                }
            }
            c.commit()
            return applied
        } catch (e: Exception) {
            runCatching { c.rollback() }
            throw e
        } finally {
            c.close()
        }
    }

    override fun findPendingCalendarSync(limit: Int): List<OrderRequest> =
        open().use { c ->
            c.prepareStatement(SEL + " WHERE calendar_sync_state = 'pending' ORDER BY updated_at ASC LIMIT ?")
                .use { ps ->
                    ps.setInt(1, limit)
                    ps.executeQuery().use { rs ->
                        buildList {
                            while (rs.next()) {
                                add(map(rs))
                            }
                        }
                    }
                }
        }

    override fun appendAudit(entry: StatusAuditEntry) {
        open().use { c ->
            c.prepareStatement(AUDIT_INSERT_SQL).use { ps ->
                bindAuditInsert(ps, entry)
                ps.executeUpdate()
            }
        }
    }

    override fun auditFor(orderRequestId: UUID): List<StatusAuditEntry> =
        open().use { c ->
            c.prepareStatement(
                """
                SELECT order_request_id, from_status, to_status, changed_by, note,
                       calendar_event_id, changed_at
                  FROM orders.order_status_audit
                 WHERE order_request_id = ?
                 ORDER BY id
                """.trimIndent(),
            ).use { ps ->
                ps.setObject(1, orderRequestId)
                ps.executeQuery().use { rs ->
                    buildList {
                        while (rs.next()) {
                            add(
                                StatusAuditEntry(
                                orderRequestId = rs.getObject("order_request_id", UUID::class.java),
                                fromStatus = rs.getString("from_status")?.let { requireNotNull(OrderStatus.fromWire(it)) },
                                toStatus = requireNotNull(OrderStatus.fromWire(rs.getString("to_status"))),
                                changedBy = rs.getString("changed_by"),
                                note = rs.getString("note"),
                                calendarEventId = rs.getString("calendar_event_id"),
                                changedAt = rs.getTimestamp("changed_at").toInstant(),
                                ),
                            )
                        }
                    }
                }
            }
        }

    private fun map(rs: ResultSet): OrderRequest = OrderRequest(
        id = rs.getObject("id", UUID::class.java),
        status = requireNotNull(OrderStatus.fromWire(rs.getString("status"))),
        contactName = rs.getString("contact_name"),
        replyEmail = rs.getString("reply_email"),
        replyPhone = rs.getString("reply_phone"),
        neededDate = rs.getObject("needed_date", LocalDate::class.java),
        productSummary = rs.getString("product_summary"),
        flavorPreferences = rs.getString("flavor_preferences"),
        designNotes = rs.getString("design_notes"),
        clientRef = rs.getObject("client_ref", UUID::class.java),
        calendarEventId = rs.getString("calendar_event_id"),
        calendarSyncState = requireNotNull(CalendarSyncState.fromWire(rs.getString("calendar_sync_state"))),
        createdAt = rs.getTimestamp("created_at").toInstant(),
        updatedAt = rs.getTimestamp("updated_at").toInstant(),
        statusChangedAt = rs.getTimestamp("status_changed_at")?.toInstant(),
    )

    private fun bindOrderUpdate(ps: java.sql.PreparedStatement, order: OrderRequest) {
        ps.setString(1, order.status.wire)
        ps.setString(2, order.contactName)
        ps.setString(3, order.replyEmail)
        ps.setString(4, order.replyPhone)
        ps.setObject(5, order.neededDate)
        ps.setString(6, order.productSummary)
        ps.setString(7, order.flavorPreferences)
        ps.setString(8, order.designNotes)
        ps.setObject(9, order.clientRef)
        ps.setString(10, order.calendarEventId)
        ps.setString(11, order.calendarSyncState.wire)
        ps.setTimestamp(12, order.statusChangedAt?.let(Timestamp::from))
        ps.setObject(13, order.id)
    }

    private fun bindAuditInsert(ps: java.sql.PreparedStatement, entry: StatusAuditEntry) {
        ps.setObject(1, entry.orderRequestId)
        ps.setString(2, entry.fromStatus?.wire)
        ps.setString(3, entry.toStatus.wire)
        ps.setString(4, entry.changedBy)
        ps.setString(5, entry.note)
        ps.setString(6, entry.calendarEventId)
    }

    private companion object {
        val SEL =
            "SELECT id, status, contact_name, reply_email, reply_phone, needed_date, " +
                "product_summary, flavor_preferences, design_notes, client_ref, " +
                "calendar_event_id, calendar_sync_state, created_at, updated_at, status_changed_at " +
                "FROM orders.order_request"

        val ORDER_UPDATE_SQL =
            """
            UPDATE orders.order_request
               SET status = ?, contact_name = ?, reply_email = ?, reply_phone = ?,
                   needed_date = ?, product_summary = ?, flavor_preferences = ?,
                   design_notes = ?, client_ref = ?, calendar_event_id = ?,
                   calendar_sync_state = ?, status_changed_at = ?
             WHERE id = ?
            """.trimIndent()

        val AUDIT_INSERT_SQL =
            """
            INSERT INTO orders.order_status_audit
                (order_request_id, from_status, to_status, changed_by, note, calendar_event_id)
            VALUES (?, ?, ?, ?, ?, ?)
            """.trimIndent()
    }
}
