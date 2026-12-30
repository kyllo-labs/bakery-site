package com.kyllobakes.orders.config

import java.time.Duration
import java.time.ZoneId

/** JDBC settings; absent entirely in zero-infrastructure dev runs. */
data class DbConfig(val url: String, val user: String, val password: String)

/**
 * Typed environment binding (`service-scaffold-plan.md` §4). Twelve-factor:
 * values come only from environment variables, never committed files.
 * Missing/unknown *required* config fails fast with a clear message;
 * everything else has a conservative default so a clean clone runs with no
 * configuration at all.
 */
data class AppConfig(
    val httpPort: Int,
    val businessZone: ZoneId,
    val submitHorizonDays: Long,
    val maxBodyBytes: Long,
    val rateLimitPerMinute: Int,
    val rateLimitBurst: Int,
    val globalRateLimitPerMinute: Int,
    val trustProxy: Boolean,
    val alertAdapter: String,
    val calendarAdapter: String,
    val ownerApiToken: String?,
    val db: DbConfig?,
    val migrateOnStart: Boolean,
    val syncMaxAttempts: Int,
    val syncRetryDelay: Duration,
    /** Configured PT wall-clock time for composed calendar events (`order-schema.md` §4). */
    val eventWallClockPt: String,
) {
    companion object {
        fun fromEnv(env: Map<String, String>): AppConfig {
            fun intOf(key: String, default: Int): Int {
                val raw = env[key]
                if (raw.isNullOrBlank()) return default
                return raw.toIntOrNull()
                    ?: error("configuration $key must be an integer (got '$raw')")
            }

            fun longOf(key: String, default: Long): Long {
                val raw = env[key]
                if (raw.isNullOrBlank()) return default
                return raw.toLongOrNull()
                    ?: error("configuration $key must be an integer (got '$raw')")
            }

            val alertAdapter = env["ALERT_ADAPTER"]?.takeIf { it.isNotBlank() } ?: "fake"
            val calendarAdapter = env["CALENDAR_ADAPTER"]?.takeIf { it.isNotBlank() } ?: "fake"
            // Fail fast and loud: the scaffold must never silently pretend a
            // real adapter is wired (order-api.md §2 — no real side effects).
            require(alertAdapter == "fake") {
                "ALERT_ADAPTER='$alertAdapter' is not implemented in the M2b scaffold; only 'fake' exists"
            }
            require(calendarAdapter == "fake") {
                "CALENDAR_ADAPTER='$calendarAdapter' is not implemented in the M2b scaffold; only 'fake' exists"
            }

            val dbUrl = env["DB_URL"]?.takeIf { it.isNotBlank() }
            val dbUser = env["DB_USER"]?.takeIf { it.isNotBlank() }
            val dbPassword = env["DB_PASSWORD"]
            require(!(dbUrl != null && (dbUser == null || dbPassword == null))) {
                "DB_URL requires DB_USER and DB_PASSWORD to be set"
            }
            require(!(dbUrl == null && (dbUser != null || dbPassword != null))) {
                "DB_USER/DB_PASSWORD require DB_URL to be set"
            }
            val migrateOnStart = (env["DB_MIGRATE_ON_START"] ?: "false")
                .also { require(it in setOf("true", "false")) { "DB_MIGRATE_ON_START must be true or false" } }
                .toBoolean()

            val eventWallClockPt = env["EVENT_WALL_CLOCK_PT"]?.takeIf { it.isNotBlank() } ?: "10:00"
            java.time.LocalTime.parse(eventWallClockPt) // fail fast on a bad wall clock

            return AppConfig(
                httpPort = intOf("PORT", 8080),
                businessZone = ZoneId.of(env["BUSINESS_TZ"]?.takeIf { it.isNotBlank() } ?: "America/Los_Angeles"),
                submitHorizonDays = longOf("SUBMIT_HORIZON_DAYS", 365L),
                maxBodyBytes = longOf("MAX_BODY_BYTES", 32_768L),
                rateLimitPerMinute = intOf("RATE_LIMIT_PER_MINUTE", 5),
                rateLimitBurst = intOf("RATE_LIMIT_BURST", 2),
                globalRateLimitPerMinute = intOf("RATE_LIMIT_GLOBAL_PER_MINUTE", 60),
                trustProxy = (env["TRUST_PROXY"] ?: "false") == "true",
                alertAdapter = alertAdapter,
                calendarAdapter = calendarAdapter,
                ownerApiToken = env["OWNER_API_TOKEN"]?.takeIf { it.isNotBlank() },
                db = if (dbUrl != null) DbConfig(dbUrl, requireNotNull(dbUser), dbPassword.orEmpty()) else null,
                migrateOnStart = migrateOnStart,
                syncMaxAttempts = intOf("SYNC_MAX_ATTEMPTS", 5),
                syncRetryDelay = Duration.ofSeconds(intOf("SYNC_RETRY_DELAY_SECONDS", 30).toLong()),
                eventWallClockPt = eventWallClockPt,
            )
        }

        /** Convenience for tests: defaults with a few overrides applied. */
        fun testDefaults(overrides: Map<String, String> = emptyMap()): AppConfig =
            fromEnv(overrides)
    }
}
