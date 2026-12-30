package com.kyllobakes.orders.db

import com.kyllobakes.orders.config.DbConfig
import org.flywaydb.core.Flyway
import org.flywaydb.core.api.output.MigrateResult

/**
 * Applies the versioned chain from `docs/order-schema.md` §6 (V1..V6 under
 * `src/main/resources/db/migration`). Least privilege: run as the migrator
 * role; the runtime role never DDLs (`order-schema.md` §5).
 */
object Migrations {
    fun run(db: DbConfig, target: String? = null): MigrateResult =
        Flyway.configure()
            // Flyway 13 resolves the JDBC URL against already-registered
            // plugins when dataSource() is set. PostgreSQL support ships as a
            // community DB-support module; enable it before connecting
            // (flyway docs: Database Troubleshooting → communityDBSupportEnabled).
            .communityDBSupportEnabled(true)
            .reloadPluginConfiguration()
            .dataSource(db.url, db.user, db.password)
            .schemas("orders")
            .defaultSchema("orders")
            .table("flyway_schema_history")
            .locations("classpath:db/migration")
            .apply { if (target != null) target(target) }
            .load()
            .migrate()
}

/** CLI entry: `./gradlew migrate` with DB_URL / DB_USER / DB_PASSWORD set. */
fun main() {
    val url = System.getenv("DB_URL")?.takeIf { it.isNotBlank() }
        ?: error("DB_URL is required (disposable database URL; intended for the migrator role)")
    val user = System.getenv("DB_USER")?.takeIf { it.isNotBlank() }
        ?: error("DB_USER is required")
    // Optional partial-chain target for upgrade-path testing on a disposable
    // DB only (e.g. "5" to verify V6-over-populated-table); unset = full chain.
    // Flyway's own config property, so no extra plumbing in the Gradle task.
    val target = System.getenv("FLYWAY_TARGET")?.takeIf { it.isNotBlank() }
    val result = Migrations.run(DbConfig(url, user, System.getenv("DB_PASSWORD").orEmpty()), target)
    println(
        "flyway: success=${result.success} db=${result.database} type=${result.databaseType} " +
            "version=${result.targetSchemaVersion} executed=${result.migrationsExecuted}",
    )
    if (!result.success) kotlin.system.exitProcess(1)
}
