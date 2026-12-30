# Decision log

> Running record of owner/controller decisions for this project. Baseline
> decisions from 2026-10-09 live in `handoff.md` ("Decisions to carry
> forward"); this file extends that record. A decision here is binding for
> milestone briefs until superseded by a later entry.

## 2026-12-18 — Order-service framework: Ktor

Source: `m2b-brief.md` "Gated task 1"; `service-scaffold-plan.md` §1
(non-binding recommendation was Ktor).

**Decision: framework = Ktor** (Kotlin-native; plan Candidate A).

- Authority: **owner-approved-via-controller, 2026-12-18** — delegated through
  the controller; the owner said "do whatever you would recommend."
- Spring Boot (Candidate B) is not selected. The §3 module layout stays
  framework-neutral so a later switch stays cheap.
- Companion record: `docs/toolchain.md` pins Ktor 3.6.3 and the rest of the
  toolchain from primary sources with SPDX per row. That file resolves the
  plan's `[UNVERIFIED]` markers and **requires owner sign-off before any
  scaffolding** — this decision does not by itself authorize the scaffold.

## 2026-12-15 — Acceptance-with-calendar-failure policy: option B

Source: open decision flagged in `order-api.md` §6.3, raised at M2a review.

**Decision: option B — commit `accepted` immediately; calendar event creation
is an async, retryable side-effect.**

Rationale: the owner's acceptance is the business transaction; the calendar
event is a mirror. Google API failures (token expiry, transient 5xx) must not
block or half-apply an acceptance. Option A leaves the owner with an ambiguous
"did it go through?" state and no durable record; option B persists the intent
(`status='accepted'`, `calendar_sync_state='pending'`) and reconciles
automatically. Safe because duplicate creation is already guarded by the
stored `calendarEventId` + stable external key (`order-api.md` §6).

**Conditions (part of the decision, not optional polish):**

1. The owner UI must show a visible indicator until `synced`: "event pending
   (retrying)" while `pending`, and an explicit `failed` state after retries
   exhaust, with a manual retry affordance.
2. The pending/failed badge is part of the **DoD for the accept action** in
   any UI milestone brief — it may not be deferred to a later polish pass.
3. Transitions out of `accepted` (`rescheduled`, `cancelled`) still patch the
   same tracked event when an id exists; while `pending`/`failed` they update
   the stored intent instead (no event to patch yet), and the reconciler
   applies the latest state when it finally creates.

## Rulings and recorded limits (2026-12-18, controller — M2b scaffold review)

- **Footnote ³ interpretation (order-api.md §5):** "either is legal" is read
  as implementing discretion — the service implements the ✅ `rescheduled →
  accepted` re-entry and returns `409` for the self-transition, which the
  operative rule ("only the table's ✅ edges") requires. Ruled conformant;
  the table diagonal stays `—`.
- **Retry-exhaustion counter is per-process** (`ConcurrentHashMap` in
  `CalendarSyncService`): condition 1's "after retries exhaust" holds within
  a process run; a restart resets the count. Accepted for the scaffold with
  a `KNOWN LIMITATION` code comment; persisting the attempt count is part of
  the real-adapter milestone.
- **Owner token comparison** is plain string equality in the scaffold; a
  constant-time comparison is mandatory the moment real authentication lands
  (tracked with the auth milestone, per order-api.md §2's delegated-auth note).

## Ruling — M2b fix round accepted (2026-12-18, controller)

Commit `bfb5687` on `pilot/m2b-order-service` closes the scaffold-review fix
round. Controller source verification: fix 1 (`applyTransition` — single
connection, commit only after the audit INSERT, rollback on any throw) and
fix 2 (`updateCalendarTracking` CAS `AND (?::text IS NULL OR status = ?)`,
applied=false on guard miss; `persistProviderOutcome` re-reads after every
provider call) verified directly in source — the two review Importants are
structurally impossible, not merely test-covered. Fixes 3–5 accepted on the
round's evidence (jvmToolchain(25) + `auto-download=false`; named-error env
fail-fast; fake-gateway duplicate-key fidelity), incl. its mutation-check
proof (each fix reverted → its test red → restored byte-identical) and 90
tests green from clean. The round's flagged deviation (test-local latch
decorator for the race test, since the brief's scripted-failure hook cannot
hold a call open) is accepted — production code untouched. Milestone M2b is
CLOSED at this commit pending the client-branch merge decision.

## 2026-12-25 — Operator convention: containerize the runtime (M3b follow-up)

Operator standing preference: every project with a real runtime ships a
Dockerfile + compose runnable via `docker compose up` (local or self-hosted);
the public deploy target is independent. This applies to the Kyllo Bakes
Kotlin **order service** (`service/`), not to the static marketing site. M3 is
currently building `service/**`, so containerization is deferred to **M3b**:
a multi-stage Dockerfile (JDK build → JRE/distroless runtime) plus a compose
file wiring the service + its Postgres and a healthcheck, verified with a real
`docker compose up` over HTTP. Do not add a Dockerfile to the static frontend.
Owner: M3b builder; controller reviews the diff and reproduces the build.
CLOSED 2026-12-27 (controller lane, no builder — verification is
controller-side only anyway, the fleet container has no docker daemon):
`service/Dockerfile` (gradle:jdk25 build → temurin-25 JRE alpine, non-root,
installDist) + `service/compose.yaml` (app + postgres 18 + healthchecks; dev
migrate-on-start) verified live: healthz ok, guest submit 201, owner accept
200 with fake calendar queued, both healthchecks green over 20 h. Two fixes
found during verification: PG18 wants the volume at `/var/lib/postgresql`
(a `/data` mount refuses to start), and dev port is loopback `18085` (8085
occupied on the daemon host).
