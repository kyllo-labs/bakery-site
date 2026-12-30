package com.kyllobakes.orders.repo

import com.kyllobakes.orders.TestClock
import com.kyllobakes.orders.api.AppServices
import com.kyllobakes.orders.api.orderApiModule
import com.kyllobakes.orders.config.AppConfig
import com.kyllobakes.orders.config.DbConfig
import com.kyllobakes.orders.domain.CalendarSyncState
import com.kyllobakes.orders.domain.OrderStatus
import com.kyllobakes.orders.ports.FakeAlertSender
import com.kyllobakes.orders.ports.FakeCalendarGateway
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.UUID

/**
 * M3 vertical-slice integration: the FULL HTTP surface (guest submit, owner
 * list/detail/transitions) running on [JdbcOrderRepository] against a real
 * disposable PostgreSQL — proving the slice is coherent end-to-end on
 * Postgres, not only on the in-memory fake. Synthetic PII only.
 */
class OrderSlicePostgresIntegrationTest {

    private val token = "m3-integration-token"

    @BeforeEach
    fun requireDb() = assumeTrue(System.getenv("TEST_DB_URL")?.isNotBlank() == true, "TEST_DB_URL not set")

    /**
     * This slice test owns its own database (same server, private name):
     * pending rows left by sibling repository tests would otherwise make
     * `reconcileOnce()` counts nondeterministic. Provisioning is via the
     * lane's admin bootstrap URL — never the shared DB or another project's.
     */
    private fun provisionSliceDb(): DbConfig {
        val adminUrl = System.getenv("TEST_DB_ADMIN_URL")
        assumeTrue(adminUrl?.isNotBlank() == true, "TEST_DB_ADMIN_URL not set — slice DB unavailable")
        val db = "kb_m3_slice_${UUID.randomUUID().toString().replace('-', '_').take(12)}"
        java.sql.DriverManager.getConnection(adminUrl).use { c ->
            c.createStatement().executeUpdate("CREATE DATABASE $db")
            // Flyway (as this bootstrap user) needs CREATE on the new database
            // to create schema "orders" (V1) — same grant the manual
            // provisioning does for kb_orders/kb_upgrade.
            c.createStatement().executeUpdate("GRANT CREATE, CONNECT ON DATABASE $db TO kbadmin")
        }
        val url = adminUrl.substringBeforeLast("/") + "/$db"
        // Flyway owns the schema (V1 creates it); the runtime role is granted
        // on the objects it just created. The migrator role here is the same
        // bootstrap superuser used to provision the disposable instance —
        // production provisioning stays an infrastructure action.
        // Flyway's own connection: the URL user, but the DEFAULT database in
        // this driver version — so CREATE SCHEMA orders (V1) lands in the
        // slice database, not wherever the admin URL happened to point.
        com.kyllobakes.orders.db.Migrations.run(DbConfig(url, "kbadmin", ""))
        java.sql.DriverManager.getConnection(url, "kbadmin", "").use { c ->
            c.createStatement().executeUpdate(
                """
                REVOKE ALL ON SCHEMA orders FROM PUBLIC;
                GRANT USAGE ON SCHEMA orders TO kb_orders_runtime;
                GRANT SELECT, INSERT, UPDATE ON orders.order_request TO kb_orders_runtime;
                GRANT SELECT, INSERT ON orders.order_status_audit TO kb_orders_runtime;
                GRANT UPDATE ON orders.order_status_audit_id_seq TO kb_orders_runtime;
                """.trimIndent(),
            )
        }
        return DbConfig(url, "kb_orders_runtime", "")
    }

    private fun services(db: DbConfig, gateway: FakeCalendarGateway): AppServices = AppServices(
        config = AppConfig.testDefaults(
            // The fixed test clock makes PT "today" 2026-12-18, so the
            // 2099 dates below need a wider horizon than the default 365 days.
            mapOf("OWNER_API_TOKEN" to token, "SUBMIT_HORIZON_DAYS" to "30000"),
        ),
        repository = JdbcOrderRepository(db),
        alertSender = FakeAlertSender(),
        calendarGateway = gateway,
        clock = TestClock.clock,
    )

    private fun JsonObject.error() = get("error") as JsonObject

    /**
     * Full-stack slice on Postgres: guest submit and owner reads run through
     * the real HTTP routes; transitions drive OrderService with a live clock —
     * the fixed 2026-12-18 test clock would otherwise make every future
     * needed date look past-horizon at reschedule validation.
     */
    @Test
    fun `full slice on postgres - submit replay list detail accept sync reschedule cancel audit`() = testApplication {
        val gateway = FakeCalendarGateway()
        val app = services(provisionSliceDb(), gateway)
        // Live-clock service for transitions (see above); route wiring below
        // uses the same repository/sync instances.
        var orderId = ""
        val service = com.kyllobakes.orders.service.OrderService(
            app.repository, app.alertSender, app.syncService, app.config, java.time.Clock.systemUTC()::instant,
        )
        application { orderApiModule(app) }
        val client = createClient { followRedirects = false }

        // Guest submit → 201 receipt.
        val ref = UUID.randomUUID().toString()
        val body = """{"contactName":"Slice Tester","replyEmail":"slice@example.invalid",""" +
            """"neededDate":"$PT_FUTURE","productSummary":"Synthetic slice order","clientRef":"$ref"}"""
        val created = client.post("/api/order-requests") {
            contentType(ContentType.Application.Json); setBody(body)
        }
        assertEquals(HttpStatusCode.Created, created.status)
        val id = kotlinx.serialization.json.Json.parseToJsonElement(created.bodyAsText())
            .jsonObject["reference"]!!.jsonPrimitive.content
        orderId = id

        // Replay of the same clientRef → 200, same reference (unique index).
        val replay = client.post("/api/order-requests") {
            contentType(ContentType.Application.Json); setBody(body)
        }
        assertEquals(HttpStatusCode.OK, replay.status)

        // Guest has no read path at all (§2): unauthenticated GET is 401.
        assertEquals(HttpStatusCode.Unauthorized, client.get("/api/order-requests/$id").status)

        // Owner detail.
        val detail = authed(client, "/api/order-requests/$id")
        assertEquals(HttpStatusCode.OK, detail.status)
        assertEquals("new", Json.parseToJsonElement(detail.bodyAsText()).jsonObject["status"]?.jsonPrimitive?.content)

        // Accept → option B: committed with pending; reconciler then syncs
        // exactly one event. (No wake() nudge here — AppServices.start() was
        // never called, so the reconciler runs only via these explicit calls.)
        val accepted = service.transition(UUID.fromString(orderId), OrderStatus.ACCEPTED, "slice accept", null)
        assertEquals(OrderStatus.ACCEPTED, accepted.status)
        assertEquals(CalendarSyncState.PENDING, accepted.calendarSyncState)
        assertEquals(1, app.syncService.reconcileOnce())
        val synced = app.repository.findById(UUID.fromString(id))!!
        assertEquals(CalendarSyncState.SYNCED, synced.calendarSyncState)
        assertNotNull(synced.calendarEventId)
        // This slice DB is private to the test: exactly one event exists.
        assertEquals(1, gateway.eventCount())

        // Illegal transition (accepted → declined) → rejected by the machine.
        val illegal = org.junit.jupiter.api.Assertions.assertThrows(com.kyllobakes.orders.api.ApiFailure::class.java) {
            service.transition(UUID.fromString(orderId), OrderStatus.DECLINED, null, null)
        }
        assertEquals(409, illegal.httpStatus)
        assertEquals("accepted", illegal.transition?.current)

        // Reschedule moves the SAME tracked event; cancel marks it.
        service.transition(UUID.fromString(orderId), OrderStatus.RESCHEDULED, null, java.time.LocalDate.parse(PT_FUTURE2))
        assertEquals(1, app.syncService.reconcileOnce())
        assertEquals(synced.calendarEventId, app.repository.findById(UUID.fromString(id))!!.calendarEventId)
        service.transition(UUID.fromString(orderId), OrderStatus.CANCELLED, "called off", null)
        assertEquals(1, app.syncService.reconcileOnce())
        assertEquals(true, gateway.isCancelled(synced.calendarEventId!!))

        // Audit trail persisted in Postgres: accept, reschedule, cancel, and
        // system failure rows if any — every status change has its row.
        val audit = app.repository.auditFor(UUID.fromString(id))
        assertEquals(
            listOf("new→accepted", "accepted→rescheduled", "rescheduled→cancelled"),
            audit.map { "${it.fromStatus?.wire}→${it.toStatus.wire}" },
        )

        // Owner list sees the row filtered by status; cancelled now.
        val listed = authed(client, "/api/order-requests?status=cancelled&size=100")
        val items = Json.parseToJsonElement(listed.bodyAsText()).jsonObject["items"]!!.jsonArray
        assertTrue(items.any { it.jsonObject["id"]!!.jsonPrimitive.content == id })
    }

    private suspend fun authed(client: io.ktor.client.HttpClient, path: String) =
        client.get(path) { header("Authorization", "Bearer $token") }

    private companion object {
        val Json = kotlinx.serialization.json.Json
        const val PT_FUTURE = "2099-06-01"
        const val PT_FUTURE2 = "2099-07-15"
    }
}
