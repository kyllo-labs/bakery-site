package com.kyllobakes.orders.repo

import com.kyllobakes.orders.domain.CalendarSyncState
import com.kyllobakes.orders.domain.OrderRequest
import com.kyllobakes.orders.domain.OrderStatus
import com.kyllobakes.orders.domain.StatusAuditEntry
import com.kyllobakes.orders.domain.Uuid7
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.sql.DriverManager
import java.sql.SQLException
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

private fun testDbEnabled(): Boolean = System.getenv("TEST_DB_URL")?.isNotBlank() == true

private fun connect(): java.sql.Connection = DriverManager.getConnection(
    System.getenv("TEST_DB_URL"),
    System.getenv("TEST_DB_USER"),
    System.getenv("TEST_DB_PASSWORD") ?: "",
)

/**
 * Exercises [JdbcOrderRepository] against a fresh disposable PostgreSQL
 * (`order-schema.md` §7 steps 4–5). Connects as the RUNTIME role — so every
 * pass here also demonstrates the least-privilege contract is workable.
 */
class JdbcOrderRepositoryIntegrationTest {

    private val repo by lazy {
        JdbcOrderRepository(
            com.kyllobakes.orders.config.DbConfig(
                System.getenv("TEST_DB_URL") ?: "",
                System.getenv("TEST_DB_USER") ?: "",
                System.getenv("TEST_DB_PASSWORD") ?: "",
            ),
        )
    }

    @BeforeEach
    fun requireDb() = assumeTrue(testDbEnabled(), "TEST_DB_URL not set — run via :integrationTest against the disposable DB")

    private fun newOrder(clientRef: UUID? = UUID.randomUUID(), now: Instant = Instant.now()) = OrderRequest(
        id = Uuid7.next(),
        status = OrderStatus.NEW,
        contactName = "Synthetic Integration",
        replyEmail = "integration@example.invalid",
        replyPhone = null,
        neededDate = LocalDate.now().plusDays(7),
        productSummary = "Synthetic integration row",
        flavorPreferences = null,
        designNotes = null,
        clientRef = clientRef,
        calendarEventId = null,
        calendarSyncState = CalendarSyncState.NONE,
        createdAt = now,
        updatedAt = now,
        statusChangedAt = null,
    )

    @Test
    fun `insert read and clientRef replay round trip`() {
        val order = newOrder()
        assertTrue(repo.insert(order))
        val found = repo.findById(order.id)!!
        assertEquals(OrderStatus.NEW, found.status)
        assertEquals(order.contactName, found.contactName)
        assertEquals(order.neededDate, found.neededDate)
        assertNotNull(repo.findByClientRef(order.clientRef!!))
        assertEquals(order.id, repo.findByClientRef(order.clientRef!!)!!.id)
        // Unique index blocks the replay at the storage layer (§7 step 5).
        assertEquals(false, repo.insert(order.copy(id = Uuid7.next())))
    }

    @Test
    fun `null clientRef rows are not constrained by the partial index`() {
        assertTrue(repo.insert(newOrder(clientRef = null)))
        assertTrue(repo.insert(newOrder(clientRef = null)))
    }

    @Test
    fun `update persists status and trigger maintains timestamps`() {
        val order = newOrder()
        repo.insert(order)
        val accepted = order.copy(
            status = OrderStatus.ACCEPTED,
            calendarSyncState = CalendarSyncState.PENDING,
            statusChangedAt = Instant.now(),
            updatedAt = Instant.now(),
        )
        repo.update(accepted)
        val row = repo.findById(order.id)!!
        assertEquals(OrderStatus.ACCEPTED, row.status)
        // V5 trigger set status_changed_at itself (authoritative in the DB).
        assertNotNull(row.statusChangedAt)
        assertTrue(row.updatedAt >= order.createdAt)
    }

    @Test
    fun `calendar tracking update keeps stored event id and flips state`() {
        val order = newOrder()
        repo.insert(order)
        // The V6 CHECK forbids an event id while status='new' — move to the
        // accepted family first (constraint enforcement is itself covered by
        // SchemaConstraintIntegrationTest).
        repo.update(order.copy(status = OrderStatus.ACCEPTED, statusChangedAt = Instant.now()))
        repo.updateCalendarTracking(order.id, "evt-fake-1", CalendarSyncState.SYNCED)
        val row = repo.findById(order.id)!!
        assertEquals("evt-fake-1", row.calendarEventId)
        assertEquals(CalendarSyncState.SYNCED, row.calendarSyncState)
        repo.updateCalendarTracking(order.id, null, CalendarSyncState.PENDING)
        val again = repo.findById(order.id)!!
        assertEquals("evt-fake-1", again.calendarEventId) // COALESCE keeps it
        assertEquals(CalendarSyncState.PENDING, again.calendarSyncState)
        // Relative assertion: other tests may leave pending rows in the same disposable DB.
        assertTrue(repo.findPendingCalendarSync(100).map { it.id }.contains(order.id))
    }

    @Test
    fun `list filters pages newest-first and audits append`() {
        val before = repo.list(OrderStatus.NEW, 0, 1).total
        repeat(3) { repo.insert(newOrder(now = Instant.now().plusSeconds(it.toLong()))) }
        val page = repo.list(OrderStatus.NEW, 0, 2)
        assertEquals(before + 3, page.total)
        assertEquals(2, page.items.size)
        assertTrue(page.items[0].createdAt >= page.items[1].createdAt, "newest-first")
        val order = repo.list(null, 0, 50).items.first()
        repo.appendAudit(
            StatusAuditEntry(order.id, OrderStatus.NEW, OrderStatus.ACCEPTED, "integration-test", "note", null, Instant.now()),
        )
        val audit = repo.auditFor(order.id)
        assertEquals(1, audit.size)
        assertEquals("integration-test", audit.single().changedBy)
        assertNull(audit.single().calendarEventId)
    }

    @Test
    fun `applyTransition persists state and its audit row together`() {
        val order = newOrder()
        assertTrue(repo.insert(order))
        val accepted = order.copy(
            status = OrderStatus.ACCEPTED,
            calendarSyncState = CalendarSyncState.PENDING,
            statusChangedAt = Instant.now(),
            updatedAt = Instant.now(),
        )
        repo.applyTransition(
            accepted,
            StatusAuditEntry(order.id, OrderStatus.NEW, OrderStatus.ACCEPTED, "atomicity-test", null, null, Instant.now()),
        )
        assertEquals(OrderStatus.ACCEPTED, repo.findById(order.id)!!.status)
        val audit = repo.auditFor(order.id)
        assertEquals(1, audit.size)
        assertEquals(OrderStatus.ACCEPTED, audit.single().toStatus)
    }

    @Test
    fun `applyTransition is atomic - a failing audit insert rolls back the state change`() {
        // Regression guard for order-api.md §5 ("every transition writes an
        // audit record"): the state UPDATE and the audit INSERT must share ONE
        // transaction. Arrange the audit insert to fail — it references an
        // order id that does not exist (FK violation) while the UPDATE targets
        // a real row. If the two writes are ever split back into separate
        // autocommit operations, the state change survives the failure and
        // this test goes red.
        val order = newOrder()
        assertTrue(repo.insert(order))
        val accepted = order.copy(
            status = OrderStatus.ACCEPTED,
            calendarSyncState = CalendarSyncState.PENDING,
            statusChangedAt = Instant.now(),
            updatedAt = Instant.now(),
        )
        val orphanAudit = StatusAuditEntry(
            orderRequestId = UUID.randomUUID(), // no such order -> FK rejection
            fromStatus = OrderStatus.NEW,
            toStatus = OrderStatus.ACCEPTED,
            changedBy = "atomicity-test",
            note = null,
            calendarEventId = null,
            changedAt = Instant.now(),
        )
        val failure = assertThrows(SQLException::class.java) { repo.applyTransition(accepted, orphanAudit) }
        assertEquals("23503", failure.sqlState) // foreign_key_violation on the audit insert
        // Neither write persisted: the row is untouched and no audit row exists.
        val row = repo.findById(order.id)!!
        assertEquals(OrderStatus.NEW, row.status)
        assertEquals(CalendarSyncState.NONE, row.calendarSyncState)
        assertTrue(repo.auditFor(order.id).isEmpty())
    }

    @Test
    fun `calendar tracking write is a compare-and-set on the expected status`() {
        // Fix-2 repository half: a stale tracking write must be skipped when
        // the row has moved on (e.g. cancelled under a slow provider call).
        val order = newOrder()
        repo.insert(order)
        repo.update(order.copy(status = OrderStatus.CANCELLED, statusChangedAt = Instant.now()))
        val applied = repo.updateCalendarTracking(order.id, "evt-late", CalendarSyncState.SYNCED, expectStatus = OrderStatus.ACCEPTED)
        assertEquals(false, applied) // snapshot expected 'accepted'; row is 'cancelled' -> skip
        val unchanged = repo.findById(order.id)!!
        assertNull(unchanged.calendarEventId)
        assertEquals(CalendarSyncState.NONE, unchanged.calendarSyncState)
        // The same write with the matching expectation applies.
        assertEquals(true, repo.updateCalendarTracking(order.id, "evt-late", CalendarSyncState.SYNCED, expectStatus = OrderStatus.CANCELLED))
        assertEquals(CalendarSyncState.SYNCED, repo.findById(order.id)!!.calendarSyncState)
    }

    @Test
    fun `server is the pinned major with the documented catalog`() {
        connect().use { c ->
            c.createStatement().use { s ->
                s.executeQuery("SHOW server_version").use { rs ->
                    rs.next()
                    assertTrue(rs.getString(1).startsWith("18.7"), "expected PostgreSQL 18.x, got ${rs.getString(1)}")
                }
                s.executeQuery(
                    """
                    SELECT constraint_name FROM information_schema.table_constraints
                     WHERE table_schema = 'orders' AND table_name = 'order_request'
                       AND constraint_name IN
                       ('chk_status','chk_contact_name','chk_reply_channel','chk_product_summary',
                        'chk_calendar_sync_state','chk_event_only_when_accepted_family')
                    """.trimIndent(),
                ).use { rs ->
                    val names = mutableSetOf<String>()
                    while (rs.next()) names += rs.getString(1)
                    assertEquals(
                        setOf(
                            "chk_status", "chk_contact_name", "chk_reply_channel",
                            "chk_product_summary", "chk_calendar_sync_state",
                            "chk_event_only_when_accepted_family",
                        ),
                        names,
                    )
                }
            }
        }
    }
}
