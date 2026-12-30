package com.kyllobakes.orders.api

import com.kyllobakes.orders.api.dto.ErrorBody
import com.kyllobakes.orders.api.dto.ErrorEnvelope
import com.kyllobakes.orders.api.dto.HealthResponse
import com.kyllobakes.orders.api.dto.OrderListResponse
import com.kyllobakes.orders.api.dto.OrderSummary
import com.kyllobakes.orders.api.dto.TransitionInput
import com.kyllobakes.orders.api.dto.toDetail
import com.kyllobakes.orders.api.dto.toEnvelope
import com.kyllobakes.orders.api.dto.toReceipt
import com.kyllobakes.orders.api.dto.toSummary
import com.kyllobakes.orders.domain.OrderStatus
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.call
import io.ktor.server.application.install
import io.ktor.server.plugins.BadRequestException
import io.ktor.server.plugins.calllogging.CallLogging
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.request.contentLength
import io.ktor.server.request.receive
import io.ktor.server.request.receiveText
import io.ktor.server.response.respond
import io.ktor.server.response.header
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import io.ktor.serialization.kotlinx.json.json
import io.ktor.serialization.ContentConvertException
import java.time.LocalDate
import java.time.format.DateTimeParseException
import java.util.UUID
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import org.slf4j.LoggerFactory

/**
 * HTTP surface for `docs/order-api.md`. Guest submit is public with abuse
 * controls; every owner endpoint sits behind the authenticated-owner boundary
 * (§2) — an INTERIM single bearer token (see [requireOwner]), which returns to
 * planning per §2's delegated-auth note. The owner API fails **closed** when
 * `OWNER_API_TOKEN` is unset.
 */
val strictJson = Json {
    ignoreUnknownKeys = false // §4.1: unknown fields rejected to catch client drift
    encodeDefaults = true
    explicitNulls = false // absent keys instead of null noise in envelopes/responses
}

fun Application.orderApiModule(services: AppServices) {
    val log = LoggerFactory.getLogger("com.kyllobakes.orders.api")
    install(ContentNegotiation) { json(strictJson) }
    install(CallLogging)
    install(StatusPages) {
        exception<ApiFailure> { call, cause ->
            cause.retryAfterSeconds?.let { call.response.header("Retry-After", it.toString()) }
            call.respond(HttpStatusCode.fromValue(cause.httpStatus), cause.toEnvelope())
        }
        // Ktor 3 wraps request-body deserialization problems (unknown/missing
        // fields, malformed JSON via receive<T>()) in BadRequestException.
        exception<BadRequestException> { call, _ ->
            call.respond(
                HttpStatusCode.BadRequest,
                ErrorEnvelope(ErrorBody(ErrorCodes.VALIDATION_FAILED, "The request body is not valid JSON for this endpoint.")),
            )
        }
        exception<Throwable> { call, cause ->
            // §7: log the failure shape, never request payloads (PII).
            log.error("unhandled error serving {}: {}", call.request.local.uri, cause::class.simpleName)
            call.respond(
                HttpStatusCode.InternalServerError,
                ErrorEnvelope(ErrorBody(ErrorCodes.INTERNAL_ERROR, "The request could not be processed.")),
            )
        }
    }

    routing {
        // Health/readiness (service-scaffold-plan.md §6 item 3). No PII, no state.
        get("/healthz") { call.respond(HealthResponse()) }

        post("/api/order-requests") { guestSubmit(call, services) }

        route("/api/order-requests") {
            get {
                requireOwner(call, services)
                val statusParam = call.request.queryParameters["status"]
                val status = if (statusParam == null || statusParam.isBlank()) {
                    null
                } else {
                    OrderStatus.fromWire(statusParam)
                        ?: throw validationFailed(listOf(FieldIssue("status", "unknown_status")))
                }
                val page = call.request.queryParameters["page"]?.toIntOrNull() ?: 0
                val size = call.request.queryParameters["size"]?.toIntOrNull() ?: 20
                if (page < 0) throw validationFailed(listOf(FieldIssue("page", "must_be_non_negative")))
                if (size !in 1..100) throw validationFailed(listOf(FieldIssue("size", "must_be_1_to_100")))
                val result = services.orderService.list(status, page, size)
                call.respond(
                    OrderListResponse(
                        items = result.items.map { it.toSummary() },
                        page = page,
                        size = size,
                        total = result.total,
                    ),
                )
            }

            get("{id}") {
                requireOwner(call, services)
                val id = parseOrderId(call.parameters["id"])
                call.respond(services.orderService.detail(id).toDetail())
            }

            post("{id}/transitions") {
                requireOwner(call, services)
                val id = parseOrderId(call.parameters["id"])
                val input = try {
                    call.receive<TransitionInput>()
                } catch (_: SerializationException) {
                    throw ApiFailure(400, ErrorCodes.VALIDATION_FAILED, "The request body is not valid JSON for this endpoint.")
                } catch (_: ContentConvertException) {
                    // Ktor 3 wraps deserialization failures (incl. unknown fields).
                    throw ApiFailure(400, ErrorCodes.VALIDATION_FAILED, "The request body is not valid JSON for this endpoint.")
                }
                val to = OrderStatus.fromWire(input.to)
                    ?: throw validationFailed(listOf(FieldIssue("to", "unknown_target_state")))
                if ((input.note?.length ?: 0) > 1000) {
                    throw validationFailed(listOf(FieldIssue("note", "too_long")))
                }
                val newNeededDate = input.newNeededDate?.let { raw ->
                    try {
                        LocalDate.parse(raw.trim(), java.time.format.DateTimeFormatter.ISO_LOCAL_DATE)
                    } catch (_: DateTimeParseException) {
                        throw validationFailed(listOf(FieldIssue("newNeededDate", "must_be_iso_calendar_date")))
                    }
                }
                call.respond(services.orderService.transition(id, to, input.note, newNeededDate).toDetail())
            }

            post("{id}/calendar-sync") {
                requireOwner(call, services)
                val id = parseOrderId(call.parameters["id"])
                call.respond(services.orderService.retryCalendarSync(id).toDetail())
            }
        }
    }
}

private suspend fun guestSubmit(call: ApplicationCall, services: AppServices) {
    // Abuse controls first (§4.3): a limited request must not store anything.
    val global = services.rateLimiter.tryAcquireGlobal()
    if (global.first == com.kyllobakes.orders.service.TokenBucketRateLimiter.Verdict.LIMITED) {
        throw rateLimited(global.second)
    }
    val source = clientIp(call, services)
    val perSource = services.rateLimiter.tryAcquire(source)
    if (perSource.first == com.kyllobakes.orders.service.TokenBucketRateLimiter.Verdict.LIMITED) {
        throw rateLimited(perSource.second)
    }

    val maxBytes = services.config.maxBodyBytes
    call.request.contentLength()?.let { if (it > maxBytes) throw tooLarge() }
    val body = call.receiveText()
    if (body.toByteArray(charset("UTF-8")).size > maxBytes) throw tooLarge()

    val input = try {
        strictJson.decodeFromString<SubmitOrderInput>(body)
    } catch (_: SerializationException) {
        throw ApiFailure(400, ErrorCodes.VALIDATION_FAILED, "The request body is not valid JSON for this endpoint.")
    }
    val command = services.submitValidator.validate(input)
    val result = services.orderService.submit(command)
    val status = if (result.created) HttpStatusCode.Created else HttpStatusCode.OK
    call.respond(status, result.order.toReceipt())
}

/**
 * Owner-auth decision (M2b/M3): single bearer token from `OWNER_API_TOKEN`.
 * INTERIM — this is explicitly NOT the agreed auth mechanism; it fails closed
 * when unset and uses plain string equality (constant-time comparison is
 * mandatory with real auth, decisions.md 2026-12-18). The real mechanism
 * returns to planning per `order-api.md` §2.
 */
private fun requireOwner(call: ApplicationCall, services: AppServices) {
    val token = services.config.ownerApiToken
        ?: throw ApiFailure(503, ErrorCodes.OWNER_API_DISABLED, "The owner API is disabled: OWNER_API_TOKEN is not configured.")
    val presented = call.request.headers["Authorization"]
    if (presented != "Bearer $token") {
        throw ApiFailure(401, ErrorCodes.UNAUTHORIZED, "A valid owner bearer token is required.")
    }
}

private fun parseOrderId(raw: String?): UUID =
    raw?.let { runCatching { UUID.fromString(it) }.getOrNull() }
        ?: throw ApiFailure(404, ErrorCodes.NOT_FOUND, "No order request exists with that id.")

private fun clientIp(call: ApplicationCall, services: AppServices): String {
    if (services.config.trustProxy) {
        call.request.headers["X-Forwarded-For"]
            ?.substringBefore(',')?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.let { return it }
    }
    return call.request.local.remoteHost
}

private fun rateLimited(retryAfterSeconds: Long) =
    ApiFailure(429, ErrorCodes.RATE_LIMITED, "Too many requests. Please slow down.", retryAfterSeconds = retryAfterSeconds)

private fun tooLarge() =
    ApiFailure(413, ErrorCodes.TOO_LARGE, "The request body exceeds the configured maximum size.")
