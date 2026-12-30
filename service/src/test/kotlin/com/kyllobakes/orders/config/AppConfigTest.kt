package com.kyllobakes.orders.config

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AppConfigTest {

    @Test
    fun `clean-clone defaults need no environment at all`() {
        val config = AppConfig.fromEnv(emptyMap())
        assertEquals(8080, config.httpPort)
        assertEquals("America/Los_Angeles", config.businessZone.id)
        assertEquals(365L, config.submitHorizonDays)
        assertEquals("fake", config.alertAdapter)
        assertEquals("fake", config.calendarAdapter)
        assertEquals(null, config.db)
        assertEquals(false, config.migrateOnStart)
    }

    @Test
    fun `real adapters fail fast because the scaffold has none`() {
        for (env in listOf(mapOf("CALENDAR_ADAPTER" to "google"), mapOf("ALERT_ADAPTER" to "smtp"))) {
            val failure = assertThrows(IllegalArgumentException::class.java) { AppConfig.fromEnv(env) }
            assertTrue(failure.message!!.contains("not implemented"), failure.message!!)
        }
    }

    @Test
    fun `partial db config fails fast`() {
        assertThrows(IllegalArgumentException::class.java) {
            AppConfig.fromEnv(mapOf("DB_URL" to "jdbc:postgresql://localhost/db"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            AppConfig.fromEnv(mapOf("DB_USER" to "u", "DB_PASSWORD" to "p"))
        }
    }

    @Test
    fun `non-numeric knobs fail fast with a clear message`() {
        val failure = assertThrows(IllegalStateException::class.java) {
            AppConfig.fromEnv(mapOf("RATE_LIMIT_PER_MINUTE" to "lots"))
        }
        assertTrue(failure.message!!.contains("RATE_LIMIT_PER_MINUTE"), failure.message!!)
    }

    @Test
    fun `every numeric env fails fast on a bad value - no silent fallback to defaults`() {
        // PORT=8o8o must refuse to start rather than silently bind 8080.
        val cases = mapOf(
            "PORT" to "8o8o",
            "SUBMIT_HORIZON_DAYS" to "365x",
            "MAX_BODY_BYTES" to "many",
        )
        for ((key, bad) in cases) {
            val failure = assertThrows(IllegalStateException::class.java) {
                AppConfig.fromEnv(mapOf(key to bad))
            }
            assertTrue(failure.message!!.contains(key), "expected '$key' named in: ${failure.message}")
            assertTrue(failure.message!!.contains(bad), "expected the offending value in: ${failure.message}")
        }
    }

    @Test
    fun `bad wall clock time fails fast`() {
        assertThrows(Exception::class.java) { AppConfig.fromEnv(mapOf("EVENT_WALL_CLOCK_PT" to "25:99")) }
    }
}
