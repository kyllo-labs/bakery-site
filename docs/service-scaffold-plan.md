# Kotlin service scaffold plan (next milestone)

> Status: **proposed plan**, M2a. This describes what the *next* milestone would
> build; it authorizes nothing and installs nothing. It is design only, within
> this project's planning authority. Companions: `docs/order-api.md`,
> `docs/order-schema.md`.

## 0. Version/license verification status (read first)

`AGENTS.md` requires searching **primary sources** for external technical claims
and version choices. During this session outbound network was unavailable to the
builder: Maven Central search timed out, GitHub API calls were permission-denied
at the shell, and Code Mode `fetch` is webfetch-denied. The builder hit its
"same check twice at the same shape → stop" guardrail and stopped rather than
fabricate numbers.

Consequence: **no concrete version number in this document is verified.** Every
pin below is a placeholder marked `[UNVERIFIED]`. Before the scaffold milestone
is approved, each must be resolved from its primary source and re-recorded with
a citation. Do not treat any figure here as tested or current.

> **Resolved 2026-12-18:** all `[UNVERIFIED]` markers in this document are
> resolved in `docs/toolchain.md` (framework = Ktor, version-pinned from primary
> sources with SPDX per row, owner sign-off pending). The placeholders below are
> kept for design history only; `docs/toolchain.md` is now authoritative.

Primary sources to consult when pinning (one row per dependency):

| Component | Primary source to verify against | License family to confirm |
|---|---|---|
| Kotlin language/stdlib | kotlinlang.org docs + JetBrains/kotlin GitHub releases + Maven Central `org.jetbrains.kotlin:kotlin-stdlib` | Apache-2.0 (confirm per release) |
| JDK distribution/version | Adoptium/Temurin release notes or Oracle/OpenJDK release pages | depends on distribution (e.g., Temurin = GPL v2 + CE) — confirm chosen distro |
| Gradle | gradle.org current-release page + Gradle GitHub releases | Apache-2.0 (confirm) |
| Ktor | ktor.io + ktorio/ktor GitHub releases + Maven Central `io.ktor:ktor-server-core` | Apache-2.0 (confirm) |
| Spring Boot | spring.io/projects/spring-boot + spring-projects/spring-boot GitHub releases + Maven Central | Apache-2.0 (confirm) |
| Flyway | flywaydb.org docs + flyway/flyway GitHub releases + Maven Central `org.flywaydb:flyway-core` | Apache-2.0 core; note commercial tiers exist — confirm the OSS edition covers needs |
| PostgreSQL JDBC | jdbc.postgresql.org + pgjdbc/pgjdbc GitHub releases + Maven Central `org.postgresql:postgresql` | BSD-2-Clause (confirm) |
| PostgreSQL server | postgresql.org supported-versions page | PostgreSQL License (confirm) |
| SQL client/ORM (if any) | project site + Maven Central | license varies — research before adding |

Licensing rule for the milestone: prefer permissive (Apache/BSD/MIT-family)
dependencies; record each dependency's SPDX identifier in an allowlist reviewed
before the first lockfile is committed. No lockfile or dependency install happens
in this planning milestone.

## 1. Framework candidates

The requirement is a small HTTP JSON API serving the order-intake contract plus
background calendar side-effects. Two candidates are compared; a decision is a
gated choice, not made here.

### Candidate A — Ktor (Kotlin-native)

- Pros: idiomatic Kotlin, lightweight, coroutine-native, small footprint, good
  fit for a single small service; fewer moving parts than a full framework.
- Cons: fewer batteries-included features (config/validation/DI assembled from
  libraries); team familiarity may vary.
- Proposed for: minimal resource use and Kotlin-first style.

### Candidate B — Spring Boot

- Pros: mature ecosystem, built-in config/validation/data/JDBC abstractions,
  large body of documentation, easy migration-tool integration.
- Cons: heavier runtime and more structure than a one-aggregate pilot needs; more
  surface area to keep current.
- Proposed for: maximum ecosystem support if the team prefers Spring conventions.

Recommendation (non-binding): start with **Ktor** for the pilot's size, keeping
the module layout (§3) framework-neutral so a switch stays cheap. This is a
proposal for the controller/owner to accept or reject.

## 2. Toolchain requirements (separate gated task)

These must be **approved as their own gated task** before any scaffold is
created, per `AGENTS.md` ("Do not add modules or choose frameworks by default")
and the empty Commands section:

- JDK: pick a specific LTS and distribution `[UNVERIFIED]`; record exact version
  and its license.
- Kotlin compiler/plugin version `[UNVERIFIED]`; must be compatible with the
  chosen JDK and framework.
- Build tool: Gradle (version `[UNVERIFIED]`) with the Kotlin plugin pinned via
  a version catalog; wrapper checked in so builds are reproducible and do not
  depend on a globally installed Gradle.
- Migration runner (e.g., Flyway `[UNVERIFIED]`) aligned with `order-schema.md §6`.
- All versions recorded in a single version catalog / dependency-management block
  so they are auditable in one place.

No tool is installed and no version is fixed by this document.

## 3. Project layout (proposed)

A single Gradle module is sufficient for the pilot; avoid premature multi-module
splitting.

```
service/
  settings.gradle.kts
  gradle/
    libs.versions.toml          # single source of truth for all pins [UNVERIFIED]
  src/main/kotlin/com/kyllobakes/orders/
    Application.kt              # entrypoint / server bootstrap
    api/                        # HTTP routes for order-api.md endpoints
      OrderRequestsRoutes.kt
      dto/                      # request/response DTOs mirroring order-api.md
    domain/                     # OrderRequest aggregate + state machine
      OrderRequest.kt
      StateMachine.kt           # allowed-transition table from order-api.md §5
    repo/                       # persistence boundary (Postgres impl later)
      OrderRepository.kt        # interface
    ports/                      # outbound adapters the app needs
      AlertSender.kt            # owner email alert (interface)
      CalendarGateway.kt        # Google Calendar create/update/mark (interface)
    config/                     # typed config binding from env (§4)
  src/main/resources/
    db/migration/               # ordered SQL migrations (order-schema.md §6)
  src/test/kotlin/...           # unit + route tests using fakes (§5)
```

Key idea: the domain depends only on **ports** (`AlertSender`,
`CalendarGateway`, `OrderRepository`), never on a concrete provider, so dev runs
with zero infrastructure (§5).

## 4. Config / environment contract

Configuration comes from environment variables (twelve-factor), never from files
committed to Git. Secrets stay outside the repo per guardrails. Proposed keys
(names illustrative, values never committed):

| Key | Purpose | Dev default |
|---|---|---|
| `DB_URL`, `DB_USER`, `DB_PASSWORD` | JDBC connection for the runtime role | unset; required in real runs |
| `DB_MIGRATE_ON_START` | whether the app applies migrations at boot (default off; migrations normally run as the separate migrator role) | `false` |
| `BUSINESS_TZ` | business zone, default `America/Los_Angeles` | that value |
| `RATE_LIMIT_*` | submission rate-limit knobs (`order-api.md §4.3`) | conservative defaults |
| `SUBMIT_HORIZON_DAYS` | max future `neededDate` window | `365` |
| `ALERT_ADAPTER` | `fake` \| `smtp` | `fake` in dev |
| `CALENDAR_ADAPTER` | `fake` \| `google` | `fake` in dev |
| `GOOGLE_*` | Google Calendar credentials/config | unset in dev; infra-provided later |
| `SMTP_*` | owner-alert mail transport | unset in dev |

Rules: unknown/missing required config fails fast at startup with a clear
message; adapter selection drives which implementation is wired; preview vs
production use distinct values and integrations (`workflow.md`).

## 5. Fake adapters — development with zero infrastructure

To let the whole slice run locally with no accounts, hosts, or real data:

- **FakeAlertSender**: logs "alert would be sent for <reference>" to stdout with
  **no PII** (id + needed date only), honoring the privacy rules in
  `order-api.md §7`. Never sends real mail.
- **FakeCalendarGateway**: an in-memory map keyed by order id that simulates
  create/update/mark and returns deterministic fake event ids; exercises the
  create-once / update-many / retry-idempotency logic without touching Google.
- **In-memory or disposable Postgres repository** for tests: unit/route tests
  use an in-memory fake repository; integration tests target a fresh disposable
  Postgres (§7 of `order-schema.md`), never shared or production data.

With these, `./gradlew run` should serve the API end-to-end on a laptop with no
external services. Real adapters (SMTP, Google) are added behind the same ports
only when separately approved.

## 6. Definition of Done — scaffold milestone

The scaffold milestone is done only when all hold:

1. Every dependency/tool version pinned in the version catalog **from primary
   sources**, each with a citation and SPDX license recorded; no `[UNVERIFIED]`
   markers remain.
2. Toolchain (JDK/Gradle/Kotlin) approved as its own gated task and captured in
   the wrapper so a clean clone builds reproducibly.
3. Project skeleton builds and starts with the chosen framework; a health/readiness
   endpoint responds.
4. Domain model + state-machine code implement exactly the `order-api.md §5`
   transition table, with unit tests covering every legal edge and representative
   illegal edges (expect `409`).
5. Route stubs exist for the guest submit + owner list/detail/transition
   endpoints returning the documented shapes and error envelope, validated by
   tests.
6. Fake `AlertSender` and `CalendarGateway` wired by default; a local run needs
   **zero infrastructure** and produces no real notifications/calendar writes.
7. Persistence boundary defined; migrations for `order-schema.md §6` applied
   successfully against a **fresh disposable database** (test plan in
   `order-schema.md §7`), commands and results recorded as evidence.
8. Least-privilege roles exercised in the disposable DB (runtime cannot DDL or
   mutate the audit table).
9. No secrets, PII, homelab paths, or infrastructure references committed; no
   lockfile committed until licenses are reviewed and approved.
10. `AGENTS.md` Commands section updated with the now-selected, actually-run
    build/test/run commands (they may be recorded only after the scaffold exists).

## 7. Explicit non-goals for the scaffold milestone

- No deployment, hosting, DNS/TLS, account creation, or real credential use.
- No real customer data, real emails, or real Google Calendar events.
- No payments, accounts, CMS, public calendar, or WordPress changes.
- No committing lockfiles or installing dependencies until versions/licenses are
  verified and approved.
