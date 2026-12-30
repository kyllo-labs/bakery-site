package com.kyllobakes.orders

import com.kyllobakes.orders.api.defaultServices
import com.kyllobakes.orders.api.orderApiModule
import com.kyllobakes.orders.config.AppConfig
import com.kyllobakes.orders.db.Migrations
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel

/**
 * Zero-infrastructure default: no environment variables required. Fakes are
 * wired (`ALERT_ADAPTER=fake`, `CALENDAR_ADAPTER=fake`) and an in-memory
 * repository serves the whole contract (`service-scaffold-plan.md` §5).
 * Setting DB_URL (+DB_USER/DB_PASSWORD) switches to PostgreSQL;
 * `DB_MIGRATE_ON_START=true` applies migrations at boot (default off —
 * migrations normally run as the separate migrator role, `order-schema.md` §5).
 */
fun main() {
    val config = AppConfig.fromEnv(System.getenv())

    config.db?.let { db ->
        if (config.migrateOnStart) {
            val result = Migrations.run(db)
            check(result.success) { "flyway reported failure (see output above)" }
            println("flyway: ${result.migrationsExecuted} migration(s) applied; schema version ${result.targetSchemaVersion}")
        }
    }

    val services = defaultServices(config)
    val syncScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    services.syncService.start(syncScope)

    println("order-service listening on :${config.httpPort} (adapters: alert=${config.alertAdapter}, calendar=${config.calendarAdapter}, db=${if (config.db == null) "in-memory" else "postgres"})")
    try {
        embeddedServer(Netty, port = config.httpPort, host = "0.0.0.0") {
            orderApiModule(services)
        }.start(wait = true)
    } finally {
        syncScope.cancel()
    }
}
