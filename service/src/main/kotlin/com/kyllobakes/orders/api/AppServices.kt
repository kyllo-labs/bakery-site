package com.kyllobakes.orders.api

import com.kyllobakes.orders.config.AppConfig
import com.kyllobakes.orders.ports.AlertSender
import com.kyllobakes.orders.ports.CalendarGateway
import com.kyllobakes.orders.ports.FakeAlertSender
import com.kyllobakes.orders.ports.FakeCalendarGateway
import com.kyllobakes.orders.repo.InMemoryOrderRepository
import com.kyllobakes.orders.repo.JdbcOrderRepository
import com.kyllobakes.orders.repo.OrderRepository
import com.kyllobakes.orders.service.CalendarSyncService
import com.kyllobakes.orders.service.OrderService
import com.kyllobakes.orders.service.TokenBucketRateLimiter
import java.time.Clock
import java.time.LocalDate

/**
 * Composition root pieces. Everything runtime-facing is a port with a
 * provider-neutral implementation choice driven only by configuration
 * (`service-scaffold-plan.md` §3/§5): with no DB configured the service runs
 * fully in memory with fake adapters — zero infrastructure.
 */
class AppServices(
    val config: AppConfig,
    val repository: OrderRepository,
    val alertSender: AlertSender,
    val calendarGateway: CalendarGateway,
    val clock: Clock = Clock.systemUTC(),
) {
    val syncService = CalendarSyncService(repository, calendarGateway, config)

    val orderService = OrderService(repository, alertSender, syncService, config) { clock.instant() }

    val rateLimiter = TokenBucketRateLimiter(
        clock = clock,
        perMinute = config.rateLimitPerMinute,
        burst = config.rateLimitBurst,
        globalPerMinute = config.globalRateLimitPerMinute,
    )

    val submitValidator = SubmitValidator(config) { LocalDate.now(clock.withZone(config.businessZone)) }
}

/** Default wiring: in-memory repository + fake adapters unless DB is configured. */
fun defaultServices(config: AppConfig): AppServices {
    val repository: OrderRepository =
        config.db?.let { JdbcOrderRepository(it) } ?: InMemoryOrderRepository()
    return AppServices(
        config = config,
        repository = repository,
        alertSender = FakeAlertSender(),
        calendarGateway = FakeCalendarGateway(),
    )
}
