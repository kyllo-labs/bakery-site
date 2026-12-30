// Kyllo Bakes order-service — M2b scaffold.
// All versions come from gradle/libs.versions.toml (the single source of
// truth, per service-scaffold-plan.md §3). Toolchain pins: docs/toolchain.md.

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    application
}

group = "com.kyllobakes"
version = "0.0.0-scaffold"

// Signed-off toolchain pin: Eclipse Temurin 25 LTS (docs/toolchain.md row 2;
// service-scaffold-plan.md §6 item 2 requires a clean clone to build
// reproducibly). Resolved from the locally-provisioned mise JDK
// (`mise use --global java@temurin-25`); no toolchain-resolver plugin is
// declared, so Gradle performs NO network auto-download — a machine without a
// local JDK 25 fails fast with Gradle's own "no compatible toolchain" error.
kotlin {
    jvmToolchain(25)
}

repositories {
    mavenCentral()
}

dependencies {
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.ktor.server.core)
    implementation(libs.ktor.server.netty)
    implementation(libs.ktor.server.content.negotiation)
    implementation(libs.ktor.serialization.kotlinx.json)
    implementation(libs.ktor.server.call.logging)
    implementation(libs.ktor.server.status.pages)
    implementation(libs.slf4j.api)
    implementation(libs.slf4j.jdk14)
    implementation(libs.flyway.core)
    implementation(libs.flyway.database.postgresql)
    implementation(libs.postgresql)

    testImplementation(libs.junit.jupiter)
    testImplementation(libs.ktor.server.test.host)
    testImplementation(libs.kotlinx.coroutines.test)
    testRuntimeOnly(libs.junit.platform.launcher)
}

application {
    mainClass = "com.kyllobakes.orders.ApplicationKt"
}

tasks.test {
    useJUnitPlatform()
    // Integration tests target a disposable PostgreSQL and are run via
    // :integrationTest with the DB_* environment variables set.
    filter {
        excludeTestsMatching("*IntegrationTest")
    }
    testLogging {
        events("passed", "skipped", "failed")
    }
}

// Runs the Flyway migration chain against the database named by DB_URL /
// DB_USER / DB_PASSWORD (least-privilege: intended for the migrator role).
// Launched as a plain `java` process on purpose — this launch shape is
// verified end-to-end for Flyway's ServiceLoader-based plugin discovery in
// this milestone (see .opencode/env-notes.md and the M2b report: the earlier
// failure was env vars written as unresolved Provider toString values, which
// Gradle's environment(String, Object) API accepts).
tasks.register<Exec>("migrate") {
    description = "Apply Flyway migrations (db/migration) using DB_URL/DB_USER/DB_PASSWORD env vars."
    group = "verification"
    val appClasspath = sourceSets.main.get().runtimeClasspath
    dependsOn(appClasspath)
    environment("DB_URL", providers.environmentVariable("DB_URL").getOrElse(""))
    environment("DB_USER", providers.environmentVariable("DB_USER").getOrElse(""))
    environment("DB_PASSWORD", providers.environmentVariable("DB_PASSWORD").getOrElse(""))
    doFirst {
        commandLine(
            listOf(
                "${System.getProperty("java.home")}/bin/java",
                "-cp", appClasspath.asPath,
                "com.kyllobakes.orders.db.MigrateKt",
            ),
        )
    }
}

// Integration tests against a disposable PostgreSQL named by TEST_DB_URL /
// TEST_DB_USER / TEST_DB_PASSWORD. Skipped (assumption failure) when unset.
tasks.register<Test>("integrationTest") {
    description = "Run DB integration tests against a disposable PostgreSQL (TEST_DB_URL/USER/PASSWORD)."
    group = "verification"
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    useJUnitPlatform()
    filter {
        includeTestsMatching("*IntegrationTest")
    }
    environment("TEST_DB_URL", providers.environmentVariable("TEST_DB_URL").getOrElse(""))
    environment("TEST_DB_USER", providers.environmentVariable("TEST_DB_USER").getOrElse(""))
    environment("TEST_DB_PASSWORD", providers.environmentVariable("TEST_DB_PASSWORD").getOrElse(""))
    testLogging {
        events("passed", "skipped", "failed")
    }
}
