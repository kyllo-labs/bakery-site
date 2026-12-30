package com.kyllobakes.orders.api

import com.kyllobakes.orders.TestApp
import com.kyllobakes.orders.TestClock
import com.kyllobakes.orders.submitBody
import io.ktor.client.HttpClient
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.UUID

/**
 * Route-level contract tests via Ktor's test host with the default fake
 * wiring — zero infrastructure (DoD items 3, 5, 6).
 */
class OrderApiRouteTest {

    private fun JsonObject.error() = get("error") as JsonObject

    private fun HttpRequestBuilder.auth(app: TestApp) {
        header("Authorization", "Bearer ${requireNotNull(app.config.ownerApiToken)}")
    }

    private suspend fun HttpClient.submitAndExtractReference(): String {
        val response = post("/api/order-requests") {
            contentType(ContentType.Application.Json)
            setBody(submitBody())
        }
        assertEquals(HttpStatusCode.Created, response.status)
        return strictJson.parseToJsonElement(response.bodyAsText()).jsonObject["reference"]!!.jsonPrimitive.content
    }

    private suspend fun authedGet(client: HttpClient, app: TestApp, path: String): HttpResponse =
        client.get(path) { auth(app) }

    @Test
    fun `health endpoint responds`() = testApplication {
        val app = TestApp()
        application { orderApiModule(app.services) }
        val response = client.get("/healthz")
        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals("ok", strictJson.parseToJsonElement(response.bodyAsText()).jsonObject["status"]?.jsonPrimitive?.content)
    }

    @Test
    fun `guest submit returns 201 receipt with no PII echo`() = testApplication {
        val app = TestApp()
        application { orderApiModule(app.services) }
        val body = submitBody(contactName = "PII Name Must Not Echo")
        val response = client.post("/api/order-requests") {
            contentType(ContentType.Application.Json)
            setBody(body)
        }
        assertEquals(HttpStatusCode.Created, response.status)
        val json = response.bodyAsText()
        val receipt = strictJson.parseToJsonElement(json).jsonObject
        assertEquals("new", receipt["status"]?.jsonPrimitive?.content)
        assertNotNull(receipt["reference"])
        assertNotNull(receipt["receivedAt"])
        assertFalse("PII Name Must Not Echo" in json)
        assertFalse("guest@example.invalid" in json)
    }

    @Test
    fun `replayed clientRef returns 200 with the same receipt shape`() = testApplication {
        val app = TestApp()
        application { orderApiModule(app.services) }
        val body = submitBody()
        val first = client.post("/api/order-requests") {
            contentType(ContentType.Application.Json); setBody(body)
        }
        val second = client.post("/api/order-requests") {
            contentType(ContentType.Application.Json); setBody(body)
        }
        assertEquals(HttpStatusCode.Created, first.status)
        assertEquals(HttpStatusCode.OK, second.status)
        assertEquals(
            strictJson.parseToJsonElement(first.bodyAsText()).jsonObject["reference"],
            strictJson.parseToJsonElement(second.bodyAsText()).jsonObject["reference"],
        )
    }

    @Test
    fun `validation failures use the uniform envelope`() = testApplication {
        val app = TestApp()
        application { orderApiModule(app.services) }
        val response = client.post("/api/order-requests") {
            contentType(ContentType.Application.Json)
            setBody(
                submitBody(
                    contactName = "",
                    replyEmail = null,
                    replyPhone = null,
                    neededDate = "2020-01-01",
                    productSummary = "",
                ),
            )
        }
        assertEquals(HttpStatusCode.BadRequest, response.status)
        val error = strictJson.parseToJsonElement(response.bodyAsText()).jsonObject.error()
        assertEquals("validation_failed", error["code"]?.jsonPrimitive?.content)
        val fields = error["fields"]!!.jsonArray.map {
            it.jsonObject["field"]!!.jsonPrimitive.content to it.jsonObject["issue"]!!.jsonPrimitive.content
        }
        assertTrue("contactName" in fields.map { it.first })
        assertTrue(("neededDate" to "must_be_future_pt") in fields)
    }

    @Test
    fun `unknown fields are rejected (strict parsing)`() = testApplication {
        val app = TestApp()
        application { orderApiModule(app.services) }
        val body = submitBody().removeSuffix("}") + ",\"sneakyExtra\":true}"
        val response = client.post("/api/order-requests") {
            contentType(ContentType.Application.Json)
            setBody(body)
        }
        assertEquals(HttpStatusCode.BadRequest, response.status)
        assertEquals(
            "validation_failed",
            strictJson.parseToJsonElement(response.bodyAsText()).jsonObject.error()["code"]?.jsonPrimitive?.content,
        )
    }

    @Test
    fun `oversized body is rejected with too_large`() = testApplication {
        val app = TestApp(overrides = mapOf("MAX_BODY_BYTES" to "150"))
        application { orderApiModule(app.services) }
        val response = client.post("/api/order-requests") {
            contentType(ContentType.Application.Json)
            setBody(submitBody(designNotes = "q".repeat(400)))
        }
        assertEquals(HttpStatusCode.PayloadTooLarge, response.status)
        assertEquals(
            "too_large",
            strictJson.parseToJsonElement(response.bodyAsText()).jsonObject.error()["code"]?.jsonPrimitive?.content,
        )
    }

    @Test
    fun `rate limit returns 429 with Retry-After and stores nothing`() = testApplication {
        val app = TestApp(overrides = mapOf("RATE_LIMIT_PER_MINUTE" to "1", "RATE_LIMIT_BURST" to "0"))
        application { orderApiModule(app.services) }
        val first = client.post("/api/order-requests") {
            contentType(ContentType.Application.Json); setBody(submitBody())
        }
        val second = client.post("/api/order-requests") {
            contentType(ContentType.Application.Json); setBody(submitBody())
        }
        assertEquals(HttpStatusCode.Created, first.status)
        assertEquals(HttpStatusCode.TooManyRequests, second.status)
        assertNotNull(second.headers["Retry-After"])
        assertEquals(
            "rate_limited",
            strictJson.parseToJsonElement(second.bodyAsText()).jsonObject.error()["code"]?.jsonPrimitive?.content,
        )
        // Only the first submission was stored.
        assertEquals(1, app.repository.list(null, 0, 10).total)
    }

    @Test
    fun `owner api fails closed when no token is configured`() = testApplication {
        val app = TestApp(overrides = mapOf("OWNER_API_TOKEN" to ""))
        application { orderApiModule(app.services) }
        val response = client.get("/api/order-requests")
        assertEquals(HttpStatusCode.ServiceUnavailable, response.status)
        assertEquals(
            "owner_api_disabled",
            strictJson.parseToJsonElement(response.bodyAsText()).jsonObject.error()["code"]?.jsonPrimitive?.content,
        )
    }

    @Test
    fun `owner endpoints require the bearer token`() = testApplication {
        val app = TestApp()
        application { orderApiModule(app.services) }
        assertEquals(HttpStatusCode.Unauthorized, client.get("/api/order-requests").status)
        assertEquals(
            HttpStatusCode.Unauthorized,
            client.get("/api/order-requests") { header("Authorization", "Bearer wrong") }.status,
        )
    }

    @Test
    fun `owner list is newest-first with minimal items`() = testApplication {
        val app = TestApp()
        application { orderApiModule(app.services) }
        val firstId = client.submitAndExtractReference()
        val secondId = client.submitAndExtractReference()

        val response = authedGet(client, app, "/api/order-requests?size=10")
        assertEquals(HttpStatusCode.OK, response.status)
        val json = strictJson.parseToJsonElement(response.bodyAsText()).jsonObject
        val items = json["items"]!!.jsonArray
        assertEquals(2, items.size)
        // With the fixed test clock both rows share createdAt, so order is
        // asserted as a set here; newest-first ordering itself is covered by
        // InMemoryOrderRepositoryTest.
        assertEquals(
            setOf(firstId, secondId),
            items.map { it.jsonObject["id"]?.jsonPrimitive?.content }.toSet(),
        )
        // list items are minimal — no free-text/PII payload beyond the name
        assertFalse("productSummary" in items[0].toString())
        assertFalse("replyEmail" in items[0].toString())
        assertNotNull(items[0].jsonObject["calendarSyncState"])

        val filtered = authedGet(client, app, "/api/order-requests?status=accepted")
        assertEquals(0, strictJson.parseToJsonElement(filtered.bodyAsText()).jsonObject["total"]!!.jsonPrimitive.int)
    }

    @Test
    fun `owner detail includes full fields and calendar tracking`() = testApplication {
        val app = TestApp()
        application { orderApiModule(app.services) }
        val id = client.submitAndExtractReference()
        val response = authedGet(client, app, "/api/order-requests/$id")
        assertEquals(HttpStatusCode.OK, response.status)
        val detail = strictJson.parseToJsonElement(response.bodyAsText()).jsonObject
        assertEquals("new", detail["status"]?.jsonPrimitive?.content)
        assertEquals("none", detail["calendarSyncState"]?.jsonPrimitive?.content)
        assertNull(detail["calendarEventId"]?.jsonPrimitive?.contentOrNull)
        assertNotNull(detail["productSummary"])

        assertEquals(
            HttpStatusCode.NotFound,
            authedGet(client, app, "/api/order-requests/${UUID.randomUUID()}").status,
        )
    }

    @Test
    fun `transition endpoint returns updated state and 409 names current and allowed`() = testApplication {
        val app = TestApp()
        application { orderApiModule(app.services) }
        val id = client.submitAndExtractReference()

        val illegal = client.post("/api/order-requests/$id/transitions") {
            auth(app)
            contentType(ContentType.Application.Json)
            setBody("""{"to":"rescheduled","newNeededDate":"${TestClock.todayPt}"}""")
        }
        assertEquals(HttpStatusCode.Conflict, illegal.status)
        val error = strictJson.parseToJsonElement(illegal.bodyAsText()).jsonObject.error()
        assertEquals("conflict", error["code"]?.jsonPrimitive?.content)
        assertEquals("new", error["transition"]!!.jsonObject["current"]?.jsonPrimitive?.content)
        assertEquals(
            listOf("accepted", "cancelled", "declined"),
            error["transition"]!!.jsonObject["allowed"]!!.jsonArray.map { it.jsonPrimitive.content },
        )

        val ok = client.post("/api/order-requests/$id/transitions") {
            auth(app)
            contentType(ContentType.Application.Json)
            setBody("""{"to":"accepted","note":"synthetic acceptance"}""")
        }
        assertEquals(HttpStatusCode.OK, ok.status)
        val detail = strictJson.parseToJsonElement(ok.bodyAsText()).jsonObject
        assertEquals("accepted", detail["status"]?.jsonPrimitive?.content)
        // Option B: acceptance committed with a visible pending calendar state.
        assertEquals("pending", detail["calendarSyncState"]?.jsonPrimitive?.content)
    }

    @Test
    fun `transition with unknown field or target is a validation failure`() = testApplication {
        val app = TestApp()
        application { orderApiModule(app.services) }
        val id = client.submitAndExtractReference()
        val unknownTarget = client.post("/api/order-requests/$id/transitions") {
            auth(app)
            contentType(ContentType.Application.Json)
            setBody("""{"to":"shipped"}""")
        }
        assertEquals(HttpStatusCode.BadRequest, unknownTarget.status)
        val unknownField = client.post("/api/order-requests/$id/transitions") {
            auth(app)
            contentType(ContentType.Application.Json)
            setBody("""{"to":"accepted","mystery":1}""")
        }
        assertEquals(HttpStatusCode.BadRequest, unknownField.status)
    }

    @Test
    fun `calendar retry on an order with no tracked event conflicts`() = testApplication {
        val app = TestApp()
        application { orderApiModule(app.services) }
        val id = client.submitAndExtractReference()
        val response = client.post("/api/order-requests/$id/calendar-sync") { auth(app) }
        assertEquals(HttpStatusCode.Conflict, response.status)
    }
}
