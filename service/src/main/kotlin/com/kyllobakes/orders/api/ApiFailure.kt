package com.kyllobakes.orders.api

/**
 * Uniform error envelope from `docs/order-api.md` §4.1. Codes beyond the
 * guest-submit list are additions needed by the owner endpoints and are
 * documented in the M2b report: `unauthorized`, `owner_api_disabled`,
 * `conflict`, `not_found`, `internal_error`.
 */
data class ApiFailure(
    val httpStatus: Int,
    val code: String,
    override val message: String,
    val fields: List<FieldIssue> = emptyList(),
    val retryAfterSeconds: Long? = null,
    val transition: TransitionConflict? = null,
) : RuntimeException(message)

data class FieldIssue(val field: String, val issue: String)

/** Extra body data for 409s ("names the current state and the allowed targets"). */
data class TransitionConflict(val current: String, val allowed: List<String>)

object ErrorCodes {
    const val VALIDATION_FAILED = "validation_failed"
    const val RATE_LIMITED = "rate_limited"
    const val TOO_LARGE = "too_large"
    const val UNSUPPORTED = "unsupported"
    const val UNAUTHORIZED = "unauthorized"
    const val OWNER_API_DISABLED = "owner_api_disabled"
    const val CONFLICT = "conflict"
    const val NOT_FOUND = "not_found"
    const val INTERNAL_ERROR = "internal_error"
}

fun validationFailed(fields: List<FieldIssue>): ApiFailure =
    ApiFailure(400, ErrorCodes.VALIDATION_FAILED, "The submission did not pass validation.", fields)
