package com.kyllobakes.orders.api

import com.kyllobakes.orders.config.AppConfig
import java.time.LocalDate
import java.util.UUID

/** Validated guest submission (`order-api.md` §4.1), already normalized. */
data class SubmitCommand(
    val contactName: String,
    val replyEmail: String?,
    val replyPhone: String?,
    val neededDate: LocalDate,
    val productSummary: String,
    val flavorPreferences: String?,
    val designNotes: String?,
    val clientRef: UUID,
)

/**
 * Server-authoritative validation for the guest form (§4.1). Client hints are
 * advisory only. Unknown JSON fields are rejected at deserialization (strict
 * kotlinx-serialization), not here.
 */
class SubmitValidator(private val config: AppConfig, private val todayPt: () -> LocalDate) {

    fun validate(input: SubmitOrderInput): SubmitCommand {
        val issues = mutableListOf<FieldIssue>()

        val contactName = input.contactName.trim()
        if (contactName.isEmpty() || contactName.length > 120) {
            issues += FieldIssue("contactName", "must_be_1_to_120_chars_after_trim")
        }

        val email = input.replyEmail?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        val phone = input.replyPhone?.trim()?.let { normalizePhone(it) }
        if (email == null && phone == null) {
            issues += FieldIssue("replyEmail", "at_least_one_reply_channel_required")
            issues += FieldIssue("replyPhone", "at_least_one_reply_channel_required")
        }
        if (input.replyEmail != null && input.replyEmail.isNotBlank() && email == null) {
            issues += FieldIssue("replyEmail", "malformed")
        }
        if (email != null && !EMAIL_SHAPE.matches(email)) {
            issues += FieldIssue("replyEmail", "malformed")
        }
        if (email != null && email.length > 320) {
            issues += FieldIssue("replyEmail", "too_long")
        }
        if (input.replyPhone != null && input.replyPhone.isNotBlank() && phone == null) {
            issues += FieldIssue("replyPhone", "malformed")
        }
        if (phone != null && phone.length > 32) {
            issues += FieldIssue("replyPhone", "too_long")
        }

        val neededDate = parseDate(input.neededDate)
        val today = todayPt()
        when {
            neededDate == null -> issues += FieldIssue("neededDate", "must_be_iso_calendar_date")
            neededDate.isBefore(today) -> issues += FieldIssue("neededDate", "must_be_future_pt")
            neededDate.isAfter(today.plusDays(config.submitHorizonDays)) ->
                issues += FieldIssue("neededDate", "beyond_horizon")
        }

        val productSummary = input.productSummary.trim()
        if (productSummary.isEmpty() || productSummary.length > 500) {
            issues += FieldIssue("productSummary", "must_be_1_to_500_chars")
        }

        val flavor = input.flavorPreferences?.trim()?.takeIf { it.isNotEmpty() }
        if ((flavor?.length ?: 0) > 1000) issues += FieldIssue("flavorPreferences", "too_long")
        val design = input.designNotes?.trim()?.takeIf { it.isNotEmpty() }
        if ((design?.length ?: 0) > 1000) issues += FieldIssue("designNotes", "too_long")

        val clientRef = parseUuid(input.clientRef)
        if (clientRef == null) issues += FieldIssue("clientRef", "must_be_uuid")

        if (issues.isNotEmpty()) throw validationFailed(issues)

        return SubmitCommand(
            contactName = contactName,
            replyEmail = email,
            replyPhone = phone,
            neededDate = requireNotNull(neededDate),
            productSummary = productSummary,
            flavorPreferences = flavor,
            designNotes = design,
            clientRef = requireNotNull(clientRef),
        )
    }

    private fun parseDate(raw: String): LocalDate? =
        runCatching { LocalDate.parse(raw.trim(), java.time.format.DateTimeFormatter.ISO_LOCAL_DATE) }.getOrNull()

    private fun parseUuid(raw: String): UUID? = runCatching { UUID.fromString(raw.trim()) }.getOrNull()

    /**
     * Normalize separators, keep a leading `+` when present; 7–15 digits
     * required. No country inference — E.164 completion is "where possible"
     * (§4.1) and inventing a country code would be inventing policy.
     */
    private fun normalizePhone(raw: String): String? {
        val plus = raw.startsWith("+")
        val digits = raw.filter { it.isDigit() }
        val ok = digits.length in 7..15 && raw.all { it.isDigit() || "+ ()-.".contains(it) }
        if (!ok) return null
        return if (plus) "+$digits" else digits
    }

    private companion object {
        // Basic RFC-5322-shape check, per §4.1 ("basic").
        val EMAIL_SHAPE = Regex("^[A-Za-z0-9._%+\\-]+@[A-Za-z0-9.\\-]+\\.[A-Za-z]{2,}$")
    }
}

/** Raw guest submission body; strict parsing rejects unknown fields. */
@kotlinx.serialization.Serializable
data class SubmitOrderInput(
    val contactName: String,
    val replyEmail: String? = null,
    val replyPhone: String? = null,
    val neededDate: String,
    val productSummary: String,
    val flavorPreferences: String? = null,
    val designNotes: String? = null,
    val clientRef: String,
)
