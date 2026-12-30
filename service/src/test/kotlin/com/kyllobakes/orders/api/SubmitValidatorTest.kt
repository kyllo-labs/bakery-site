package com.kyllobakes.orders.api

import com.kyllobakes.orders.TestApp
import com.kyllobakes.orders.TestClock
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SubmitValidatorTest {

    private val app = TestApp()
    private val validator = SubmitValidator(app.config) { java.time.LocalDate.parse(TestClock.todayPt) }

    private fun input(
        contactName: String = "Synthetic Tester",
        replyEmail: String? = "guest@example.invalid",
        replyPhone: String? = null,
        neededDate: String = TestClock.todayPt,
        productSummary: String = "Test order",
        flavorPreferences: String? = null,
        designNotes: String? = null,
        clientRef: String = java.util.UUID.randomUUID().toString(),
    ) = SubmitOrderInput(contactName, replyEmail, replyPhone, neededDate, productSummary, flavorPreferences, designNotes, clientRef)

    @Test
    fun `valid submission normalizes email and trims fields`() {
        val cmd = validator.validate(input(contactName = "  Synthetic Tester  ", replyEmail = "Guest@Example.INVALID"))
        assertEquals("Synthetic Tester", cmd.contactName)
        assertEquals("guest@example.invalid", cmd.replyEmail)
        assertNotNull(cmd.neededDate)
    }

    @Test
    fun `phone-only submission is accepted and normalized`() {
        val cmd = validator.validate(input(replyEmail = null, replyPhone = "+1 (253) 555-0100"))
        assertEquals("+12535550100", cmd.replyPhone)
    }

    @Test
    fun `at least one reply channel required`() {
        val failure = assertThrows(ApiFailure::class.java) {
            validator.validate(input(replyEmail = null, replyPhone = null))
        }
        assertEquals(400, failure.httpStatus)
        assertTrue(failure.fields.any { it.field == "replyEmail" })
        assertTrue(failure.fields.any { it.field == "replyPhone" })
    }

    @Test
    fun `malformed email rejected`() {
        val failure = assertThrows(ApiFailure::class.java) { validator.validate(input(replyEmail = "not-an-email")) }
        assertTrue(failure.fields.any { it.field == "replyEmail" && it.issue == "malformed" })
    }

    @Test
    fun `blank or oversized contact name rejected`() {
        assertTrue(
            assertThrows(ApiFailure::class.java) { validator.validate(input(contactName = "   ")) }
                .fields.any { it.field == "contactName" },
        )
        assertTrue(
            assertThrows(ApiFailure::class.java) { validator.validate(input(contactName = "x".repeat(121))) }
                .fields.any { it.field == "contactName" },
        )
    }

    @Test
    fun `neededDate must be today-or-later in Pacific Time`() {
        val failure = assertThrows(ApiFailure::class.java) {
            validator.validate(input(neededDate = "2026-12-17")) // yesterday PT
        }
        assertEquals("must_be_future_pt", failure.fields.single().issue)
    }

    @Test
    fun `neededDate beyond horizon rejected`() {
        val failure = assertThrows(ApiFailure::class.java) {
            validator.validate(input(neededDate = "2027-12-31")) // > 365 days
        }
        assertEquals("beyond_horizon", failure.fields.single().issue)
    }

    @Test
    fun `neededDate must be an ISO calendar date`() {
        val failure = assertThrows(ApiFailure::class.java) { validator.validate(input(neededDate = "12/25/2026")) }
        assertEquals("must_be_iso_calendar_date", failure.fields.single().issue)
    }

    @Test
    fun `product summary required and capped at 500`() {
        assertTrue(
            assertThrows(ApiFailure::class.java) { validator.validate(input(productSummary = "  ")) }
                .fields.any { it.field == "productSummary" },
        )
        assertTrue(
            assertThrows(ApiFailure::class.java) { validator.validate(input(productSummary = "x".repeat(501))) }
                .fields.any { it.field == "productSummary" },
        )
    }

    @Test
    fun `free text fields capped at 1000`() {
        val failure = assertThrows(ApiFailure::class.java) {
            validator.validate(input(flavorPreferences = "y".repeat(1001), designNotes = "z".repeat(1001)))
        }
        assertEquals(setOf("flavorPreferences", "designNotes"), failure.fields.map { it.field }.toSet())
    }

    @Test
    fun `clientRef must be a uuid`() {
        val failure = assertThrows(ApiFailure::class.java) { validator.validate(input(clientRef = "not-a-uuid")) }
        assertEquals("must_be_uuid", failure.fields.single().issue)
    }

    @Test
    fun `missing optional fields stay null`() {
        val cmd = validator.validate(input(flavorPreferences = null, designNotes = null, replyPhone = null))
        assertNull(cmd.flavorPreferences)
        assertNull(cmd.designNotes)
        assertNull(cmd.replyPhone)
    }
}
