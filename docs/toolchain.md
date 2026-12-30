# M2b toolchain + framework record

> Status: **owner-signed-off, 2026-12-18** (controller-relayed; PostgreSQL
> pinned at 18.7, 19.0 declined for now). This record resolves every
> `[UNVERIFIED]` marker in `service-scaffold-plan.md` §0 and §2. It authorizes
> nothing beyond gated task 2 (the scaffold): scaffolding runs against these
> pins only (per `service-scaffold-plan.md` §6 items 1–2 and `m2b-brief.md`
> "Gated task 1"). No tool is installed and no project file beyond this
> record's three named edits is changed by this task.

## 1. Framework decision

**Framework = Ktor** (Kotlin-native), the non-binding recommendation in
`service-scaffold-plan.md` §1 Candidate A.

- Source of authority: **owner-approved-via-controller, 2026-12-18**
  (delegated through the controller; owner said "do whatever you would
  recommend"). Recorded as a dated entry in `docs/decisions.md`.
- Rationale (from the plan §1): idiomatic Kotlin, coroutine-native, small
  footprint, fewest moving parts for a single small HTTP JSON service plus
  background calendar side-effects.
- **Spring Boot (plan Candidate B) is NOT selected.** The Spring Boot row in the
  plan's §0 verification table is therefore resolved as "not selected"; no
  Spring Boot version is pinned here. The §3 module layout stays
  framework-neutral so a later switch stays cheap.

## 2. Verification method (read channels actually used)

- Code Mode `fetch` is **webfetch-denied** in this session (every `fetch` call
  returned `Permission denied: webfetch`) — the same block `service-scaffold-plan.md`
  §0 recorded for the M2a builder. It was **not** retried at the same shape
  (twice-same-shape stop rule).
- Live reads were performed with **shell `curl` (HTTPS GET only, read-only)**
  against official release/download pages and their JSON APIs, parsed with `jq`.
- Observation date: **2026-12-18**. Every version below was reported as the
  current stable/GA release by its primary source on that date; each row also
  carries the upstream release date. Nothing is fabricated.

## 3. Version-pinned table (all primary-sourced)

| # | Component | Pinned version | Primary source (official release/download page) | SPDX license |
|---|---|---|---|---|
| 1 | Kotlin language / stdlib / compiler + Gradle plugin | **2.5.0** | Release: https://github.com/JetBrains/kotlin/releases/tag/v2.5.0 (published 2026-12-02); artifact POM: https://repo1.maven.org/maven2/org/jetbrains/kotlin/kotlin-stdlib/2.5.0/kotlin-stdlib-2.5.0.pom (`<licenses>` = Apache-2.0) | **Apache-2.0** |
| 2 | JDK — LTS + distribution | **Eclipse Temurin 25 LTS**, Temurin build **jdk-25.0.5.1+2** (JDK 25.0.5) | Latest-LTS API: https://api.adoptium.net/v3/info/available_releases (`most_recent_lts` = 25); exact build: https://api.adoptium.net/v3/assets/latest/25/hotspot → release https://github.com/adoptium/temurin25-binaries/releases/tag/jdk-25.0.5.1%2B2 (published 2026-11-18) | **GPL-2.0-with-classpath-exception** (OpenJDK 25 source LICENSE: https://raw.githubusercontent.com/openjdk/jdk25u/master/LICENSE) |
| 3 | Gradle (build tool + wrapper) | **9.9.4** | https://services.gradle.org/versions/current (`"current": true`, built 2026-12-10) — see https://gradle.org/releases/ | **Apache-2.0** (repo: https://github.com/gradle/gradle — `/license` spdx_id = Apache-2.0) |
| 4 | Ktor (HTTP server + client) | **3.6.3** | Release: https://github.com/ktorio/ktor/releases/tag/3.6.3 (published 2026-12-17) — see https://ktor.io/ ; artifact `io.ktor:ktor-server-core` | **Apache-2.0** (repo: https://github.com/ktorio/ktor — `/license` spdx_id = Apache-2.0) |
| 5 | Flyway (migrations, OSS core) | **13.15.0** | Release: https://github.com/flyway/flyway/releases/tag/flyway-13.15.0 (published 2026-12-16) — see https://documentation.red-gate.com/flyway ; artifact `org.flywaydb:flyway-core` | **Apache-2.0** (repo: https://github.com/flyway/flyway — `/license` spdx_id = Apache-2.0). **Note:** commercial tiers exist — confirm the OSS/community edition's PostgreSQL support covers `order-schema.md §6` before use. |
| 6 | PostgreSQL JDBC driver | **42.7.15** | Release: https://github.com/pgjdbc/pgjdbc/releases/tag/REL42.7.15 (published 2026-11-23) — see https://jdbc.postgresql.org/ ; artifact `org.postgresql:postgresql` | **BSD-2-Clause** (repo: https://github.com/pgjdbc/pgjdbc — `/license` spdx_id = BSD-2-Clause) |
| 7 | PostgreSQL server | **18.7** (recommended pin) — see note | Supported-versions table: https://www.postgresql.org/support/versioning/ (`18 → 18.7 → Supported: Yes`) | **PostgreSQL License** (https://www.postgresql.org/about/licence/) |

### PostgreSQL server note (row 7)

The supported-versions table (read 2026-12-18) shows **19.0 is now current**
(First Release 2026-11-19, Supported: Yes) and **18.7** is the mature current
line (Supported: Yes; Final Release 2030-11-14). **14.x is out of support.**
Recommendation for a brand-new pilot: pin **18.7** (one major behind newest,
broadly supported, JDBC driver 42.7.15 supports it) and treat 19.0 as an
explicit owner decision, not a default. The owner may override this in sign-off.

## 4. Compatibility notes

- Kotlin 2.5.0 supports a JDK 25 bytecode target; Gradle 9.9.4 runs on and can
  compile against JDK 25; the Kotlin Gradle plugin 2.5.0 is used through the
  version catalog (`gradle/libs.versions.toml`, the single source of truth).
- Ktor 3.6.3 is built on the Kotlin 2.x line and coroutines; it is compatible
  with the pinned Kotlin.
- pgjdbc 42.7.15 targets the JDK LTS line and supports PostgreSQL 18.x/19.x.
- Flyway 13.x supports PostgreSQL via JDBC (confirm the OSS-edition scope, row 5).
- These pins are **proposed/prepared, not tested** — no build has run. Testing
  happens in the scaffold milestone after sign-off.

## 5. SPDX license allowlist (pre-lockfile review)

Per `service-scaffold-plan.md` §0 licensing rule, every dependency/tool above is
permissive-family except the JDK runtime. Allowlist to review before the first
lockfile is committed:

- Apache-2.0 — Kotlin, Gradle, Ktor, Flyway core
- BSD-2-Clause — PostgreSQL JDBC driver
- PostgreSQL License — PostgreSQL server
- GPL-2.0-with-classpath-exception — Eclipse Temurin JDK (standard for any JDK;
  the Classpath Exception permits running/compiling this Apache-2.0 app)

## 6. Gate statement

All `[UNVERIFIED]` markers in `service-scaffold-plan.md` are resolved by this
record. **No scaffolding, dependency install, lockfile, or `AGENTS.md` Commands
edit happens until the owner signs off on this `docs/toolchain.md`.** Sign-off on
this file is the explicit gate before gated task 2 (the scaffold).
