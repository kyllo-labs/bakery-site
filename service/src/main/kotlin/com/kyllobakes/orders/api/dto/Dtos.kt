package com.kyllobakes.orders.api.dto

import com.kyllobakes.orders.api.FieldIssue
import com.kyllobakes.orders.api.TransitionConflict
import com.kyllobakes.orders.domain.OrderRequest
import kotlinx.serialization.Serializable
import java.time.ZoneOffset

/**
 * Wire DTOs mirroring `docs/order-api.md`. All dates cross the wire as ISO
 * strings: `neededDate` as a bare PT calendar date, instants as ISO-8601.
 * Receipts echo no stored PII (§4.1); detail is owner-boundary only (§4.2).
 */

@Serializable
data class ErrorBody(
    val code: String,
    val message: String,
    val fields: List<FieldIssueDto> = emptyList(),
    val transition: TransitionConflictDto? = null,
)

@Serializable
data class FieldIssueDto(val field: String, val issue: String)

@Serializable
data class TransitionConflictDto(val current: String, val allowed: List<String>)

@Serializable
data class ErrorEnvelope(val error: ErrorBody)

@Serializable
data class OrderReceipt(
    val reference: String,
    val receivedAt: String,
    val status: String,
)

@Serializable
data class OrderSummary(
    val id: String,
    val status: String,
    val contactName: String,
    val neededDate: String,
    val createdAt: String,
    // Additions driven by decisions.md (2026-12-15): the pending/failed badge
    // is part of the accept-action DoD, so it must be visible in owner views.
    val calendarSyncState: String,
)

@Serializable
data class OrderDetail(
    val id: String,
    val status: String,
    val contactName: String,
    val replyEmail: String?,
    val replyPhone: String?,
    val neededDate: String,
    val productSummary: String,
    val flavorPreferences: String?,
    val designNotes: String?,
    val clientRef: String?,
    val calendarEventId: String?,
    val calendarSyncState: String,
    val createdAt: String,
    val updatedAt: String,
    val statusChangedAt: String?,
)

@Serializable
data class OrderListResponse(
    val items: List<OrderSummary>,
    val page: Int,
    val size: Int,
    val total: Int,
)

@Serializable
data class TransitionInput(
    val to: String,
    val note: String? = null,
    // Scaffold decision (order-api.md §4.2): dedicated field rather than
    // overloading the free-text note for the new needed date.
    val newNeededDate: String? = null,
)

@Serializable
data class HealthResponse(val status: String = "ok")

fun OrderRequest.toReceipt(): OrderReceipt = OrderReceipt(
    reference = id.toString(),
    receivedAt = createdAt.atOffset(ZoneOffset.UTC).toString(),
    status = status.wire,
)

fun OrderRequest.toSummary(): OrderSummary = OrderSummary(
    id = id.toString(),
    status = status.wire,
    contactName = contactName,
    neededDate = neededDate.toString(),
    createdAt = createdAt.atOffset(ZoneOffset.UTC).toString(),
    calendarSyncState = calendarSyncState.wire,
)

fun OrderRequest.toDetail(): OrderDetail = OrderDetail(
    id = id.toString(),
    status = status.wire,
    contactName = contactName,
    replyEmail = replyEmail,
    replyPhone = replyPhone,
    neededDate = neededDate.toString(),
    productSummary = productSummary,
    flavorPreferences = flavorPreferences,
    designNotes = designNotes,
    clientRef = clientRef?.toString(),
    calendarEventId = calendarEventId,
    calendarSyncState = calendarSyncState.wire,
    createdAt = createdAt.atOffset(ZoneOffset.UTC).toString(),
    updatedAt = updatedAt.atOffset(ZoneOffset.UTC).toString(),
    statusChangedAt = statusChangedAt?.atOffset(ZoneOffset.UTC)?.toString(),
)

fun com.kyllobakes.orders.api.ApiFailure.toEnvelope(): ErrorEnvelope = ErrorEnvelope(
    ErrorBody(
        code = code,
        message = message,
        fields = fields.map { FieldIssueDto(it.field, it.issue) },
        transition = transition?.let { TransitionConflictDto(it.current, it.allowed) },
    ),
)

fun FieldIssue.toDto(): FieldIssueDto = FieldIssueDto(field, issue)

fun TransitionConflict.toDto(): TransitionConflictDto = TransitionConflictDto(current, allowed)
