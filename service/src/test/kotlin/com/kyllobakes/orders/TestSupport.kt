package com.kyllobakes.orders

import com.kyllobakes.orders.api.AppServices
import com.kyllobakes.orders.config.AppConfig
import com.kyllobakes.orders.ports.FakeAlertSender
import com.kyllobakes.orders.ports.FakeCalendarGateway
import com.kyllobakes.orders.repo.InMemoryOrderRepository
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

/** Fixed instants so PT "today" and idempotency are deterministic in tests. */
object TestClock {
    /** 2026-12-18T00:00 Pacific (fixed UTC instant 2026-12-18T08:00Z). */
    val nowUtc: Instant = Instant.parse("2026-12-18T08:00:00Z")
    const val todayPt: String = "2026-12-18"
    val clock: Clock = Clock.fixed(nowUtc, ZoneOffset.UTC)
}

/** Builds an all-fakes AppServices (the zero-infrastructure wiring) for tests. */
class TestApp(
    overrides: Map<String, String> = emptyMap(),
    val repository: InMemoryOrderRepository = InMemoryOrderRepository(),
    val gateway: FakeCalendarGateway = FakeCalendarGateway(),
) {
    val config: AppConfig = AppConfig.testDefaults(
        mapOf(
            "OWNER_API_TOKEN" to "test-owner-token",
            "RATE_LIMIT_PER_MINUTE" to "1000",
            "RATE_LIMIT_BURST" to "1000",
            "RATE_LIMIT_GLOBAL_PER_MINUTE" to "100000",
        ) + overrides,
    )

    val services: AppServices = AppServices(
        config = config,
        repository = repository,
        alertSender = FakeAlertSender(),
        calendarGateway = gateway,
        clock = TestClock.clock,
    )
}

/** Minimal valid guest submission body; callers copy-modify single fields. */
fun submitBody(
    contactName: String = "Asha Testerson",
    replyEmail: String? = "guest@example.invalid",
    replyPhone: String? = null,
    neededDate: String = TestClock.todayPt,
    productSummary: String = "Synthetic test cake for scaffold validation",
    flavorPreferences: String? = "vanilla",
    designNotes: String? = null,
    clientRef: String = java.util.UUID.randomUUID().toString(),
): String = buildString {
    append('{')
    val parts = mutableListOf<String>()
    fun add(key: String, value: String?) {
        if (value != null) parts += "\"$key\":\"$value\""
    }
    add("contactName", contactName)
    add("replyEmail", replyEmail)
    add("replyPhone", replyPhone)
    add("neededDate", neededDate)
    add("productSummary", productSummary)
    add("flavorPreferences", flavorPreferences)
    add("designNotes", designNotes)
    add("clientRef", clientRef)
    append(parts.joinToString(","))
    append('}')
}
