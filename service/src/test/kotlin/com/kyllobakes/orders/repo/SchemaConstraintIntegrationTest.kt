package com.kyllobakes.orders.repo

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.sql.DriverManager
import java.sql.SQLException
import java.time.LocalDate
import java.util.UUID
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue

/**
 * `order-schema.md` §7 step 3: assert the CHECK constraints reject bad data,
 * using raw SQL that deliberately bypasses app validation. Runs as the
 * RUNTIME role against the disposable DB.
 */
class SchemaConstraintIntegrationTest {

    private fun connect() = DriverManager.getConnection(
        System.getenv("TEST_DB_URL"),
        System.getenv("TEST_DB_USER") ?: "",
        System.getenv("TEST_DB_PASSWORD") ?: "",
    )

    @BeforeEach
    fun requireDb() = assumeTrue(System.getenv("TEST_DB_URL")?.isNotBlank() == true, "TEST_DB_URL not set")

    private fun insert(
        id: UUID = UUID.randomUUID(),
        status: String = "'new'",
        contactName: String = "'  '", // blank: violates chk_contact_name
        reply: String = "NULL, NULL", // both channels missing by default
        neededDate: LocalDate = LocalDate.now().plusDays(3),
        product: String = "'x'",
        calendarEventId: String = "NULL",
        syncState: String = "'none'",
    ): SQLException? =
        connect().use { c ->
            try {
                c.createStatement().executeUpdate(
                    """
                    INSERT INTO orders.order_request
                      (id, status, contact_name, reply_email, reply_phone, needed_date,
                       product_summary, client_ref, calendar_event_id, calendar_sync_state)
                    VALUES ('$id', $status, $contactName, ${reply.substringBeforeLast(",", "")
                        .ifEmpty { "NULL" }}, ${reply.substringAfterLast(", ")},
                      '$neededDate', $product, '${UUID.randomUUID()}', $calendarEventId, $syncState)
                    """.trimIndent(),
                )
                null
            } catch (e: SQLException) {
                e
            }
        }

    private fun assertRejected(failure: SQLException?, constraintFragment: String) {
        assertTrue(failure != null, "expected rejection mentioning $constraintFragment")
        val detail = failure!!.message ?: ""
        assertTrue(
            failure.sqlState == "23514" || failure.sqlState == "23505",
            "expected a constraint violation, got sqlState=${failure.sqlState}",
        )
        assertTrue(constraintFragment in detail, "expected $constraintFragment in: $detail")
    }

    @Test
    fun `blank contact name is rejected`() =
        assertRejected(insert(contactName = "'   '", reply = "'a@b.example', NULL"), "chk_contact_name")

    @Test
    fun `row with neither reply channel is rejected`() =
        assertRejected(insert(contactName = "'ok'", reply = "NULL, NULL"), "chk_reply_channel")

    @Test
    fun `out-of-set status is rejected`() =
        assertRejected(insert(contactName = "'ok'", reply = "'a@b.example', NULL", status = "'shipped'"), "chk_status")

    @Test
    fun `event id while new is rejected`() =
        assertRejected(
            insert(contactName = "'ok'", reply = "'a@b.example', NULL", calendarEventId = "'evt-x'"),
            "chk_event_only_when_accepted_family",
        )

    @Test
    fun `unknown sync state is rejected`() =
        assertRejected(
            insert(contactName = "'ok'", reply = "'a@b.example', NULL", syncState = "'someday'"),
            "chk_calendar_sync_state",
        )

    @Test
    fun `audit rows may be inserted by the runtime role`() {
        val id = UUID.randomUUID()
        connect().use { c ->
            c.createStatement().executeUpdate(
                """
                INSERT INTO orders.order_request
                    (id, status, contact_name, reply_email, reply_phone, needed_date, product_summary)
                VALUES ('$id', 'new', 'Audit Probe', 'a@b.example', NULL,
                        '${LocalDate.now().plusDays(2)}', 'synthetic')
                """.trimIndent(),
            )
            c.createStatement().executeUpdate(
                """
                INSERT INTO orders.order_status_audit
                    (order_request_id, from_status, to_status, changed_by, note, calendar_event_id)
                VALUES ('$id', 'new', 'accepted', 'constraint-test', NULL, NULL)
                """.trimIndent(),
            )
            c.createStatement().executeQuery(
                "SELECT count(*) FROM orders.order_status_audit WHERE order_request_id = '$id'",
            ).use { rs ->
                rs.next()
                assertEquals(1, rs.getInt(1))
            }
        }
    }

    @Test
    fun `duplicate client_ref is rejected by the partial unique index`() {
        val ref = UUID.randomUUID()
        connect().use { c ->
            c.createStatement().executeUpdate(
                """
                INSERT INTO orders.order_request
                    (id, status, contact_name, reply_email, reply_phone, needed_date, product_summary, client_ref)
                VALUES ('${UUID.randomUUID()}', 'new', 'Dup A', 'a@b.example', NULL,
                        '${LocalDate.now().plusDays(2)}', 'synthetic', '$ref')
                """.trimIndent(),
            )
            val failure = try {
                c.createStatement().executeUpdate(
                    """
                    INSERT INTO orders.order_request
                        (id, status, contact_name, reply_email, reply_phone, needed_date, product_summary, client_ref)
                    VALUES ('${UUID.randomUUID()}', 'new', 'Dup B', 'b@b.example', NULL,
                            '${LocalDate.now().plusDays(2)}', 'synthetic', '$ref')
                    """.trimIndent(),
                )
                null
            } catch (e: SQLException) {
                e
            }
            assertEquals("23505", failure?.sqlState)
        }
    }
}
