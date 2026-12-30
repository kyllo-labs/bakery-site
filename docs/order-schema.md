# Order-intake PostgreSQL schema + migration plan (design)

> Status: **proposed design**, M2a. No database exists; nothing here is created,
> run, or approved for execution. Companion to `docs/order-api.md`. Reflects the
> confirmed decisions in `docs/handoff.md` (Puyallup WA, pickup-only, Pacific
> Time, guest form, owner states, calendar-on-acceptance).
>
> Target engine: **PostgreSQL** (preferred stack per `AGENTS.md`). The exact
> server version is a scaffold decision to be pinned from primary sources — see
> `service-scaffold-plan.md`; this document uses only features available across
> supported PostgreSQL majors and flags any version-sensitive choice.

## 1. Design principles

- Persistence is required (requests must survive across owner sessions), so a
  relational store is justified rather than defaulted-in.
- Model one aggregate (`order_request`) plus an append-only audit table. Keep it
  minimal for the pilot; no premature normalization of free-text order details.
- Enforce the state machine in the database as well as the service, so bad data
  cannot slip past a buggy caller.
- Separate **runtime** privileges from **migration** privileges (least privilege).
- Store instants in UTC; store customer-facing calendar dates as PT calendar
  dates with explicit zone semantics (see §4).

## 2. Schema

Schema name: `orders`. All objects qualified under it.

### 2.1 Enum vs CHECK for status

Two viable representations:

- Native `CREATE TYPE order_status AS ENUM (...)`, or
- `text`/`varchar` + a `CHECK (status IN (...))` constraint.

**Chosen: `text` + CHECK.** Rationale: enum value add/remove and rename are
awkward and historically version-sensitive in PostgreSQL, whereas a CHECK can be
dropped/re-added cleanly in a migration and keeps the state set readable in the
DDL. This also avoids coupling migration ordering to enum type lifecycle. Flag:
if the team prefers enums, the transition path in §5 covers it.

### 2.2 `orders.order_request`

| Column | Type | Constraints / notes |
|---|---|---|
| `id` | `uuid` | PK. App generates UUIDv7 (time-ordered) — DB just stores `uuid`. |
| `status` | `text` | `NOT NULL DEFAULT 'new'`; `CHECK (status IN ('new','accepted','rescheduled','cancelled','declined'))`. |
| `contact_name` | `varchar(120)` | `NOT NULL`; `CHECK (length(trim(contact_name)) > 0)`. |
| `reply_email` | `citext?`/`varchar(320)` | nullable; at-least-one-channel CHECK below. Lowercase-normalized at app layer if `citext` extension is not enabled. |
| `reply_phone` | `varchar(32)` | nullable; normalized E.164-ish at app layer. |
| `needed_date` | `date` | `NOT NULL`. A **Pacific-Time calendar date** (see §4). |
| `product_summary` | `varchar(500)` | `NOT NULL`; non-blank CHECK. |
| `flavor_preferences` | `varchar(1000)` | nullable. |
| `design_notes` | `varchar(1000)` | nullable. |
| `client_ref` | `uuid` | Idempotency key from the guest client. Partial unique index (§3). |
| `calendar_event_id` | `varchar(1024)` | nullable. Google event id, set once on successful acceptance; used to update/mark the same event and to prevent duplicate creation on retry. |
| `calendar_sync_state` | `text` | `NOT NULL DEFAULT 'none'`; `CHECK (IN ('none','pending','synced','failed'))`. Supports the async-acceptance policy (option B) in `order-api.md §6.3`. |
| `created_at` | `timestamptz` | `NOT NULL DEFAULT now()`. |
| `updated_at` | `timestamptz` | `NOT NULL DEFAULT now()`. Maintained by trigger (§3). |
| `status_changed_at` | `timestamptz` | nullable. Set whenever `status` changes (audit convenience column). |

Table-level constraints:

- `chk_reply_channel`: `CHECK (reply_email IS NOT NULL OR reply_phone IS NOT NULL)`
  — enforces "at least one reply channel" at rest.
- `chk_needed_date_not_past`: application-side primarily; a DB guard could use
  `needed_date >= (now() AT TIME ZONE 'America/Los_Angeles')::date`, but this is
  time-dependent and **not** recommended as a hard constraint (it would make old
  rows fail re-validation). Recorded as an app rule only.
- `chk_event_only_when_accepted_family`: `CHECK (calendar_event_id IS NULL OR
  status IN ('accepted','rescheduled','cancelled'))` — an event id should never
  exist for `new`/`declined`. (A cancelled order may retain its id for audit.)

PII note: `contact_name`, `reply_email`, `reply_phone`, `flavor_preferences`,
`design_notes` are customer PII. They live only in this private table; they are
never copied into public read models, logs, or fixtures (per `order-api.md §7`).

### 2.3 `orders.order_status_audit` (append-only)

Records every state change for accountability and calendar-reconciliation.

| Column | Type | Notes |
|---|---|---|
| `id` | `bigint generated always as identity` | PK. |
| `order_request_id` | `uuid` | FK → `order_request(id)` `ON DELETE RESTRICT`. |
| `from_status` | `text` | nullable for the initial insert row. |
| `to_status` | `text` | `NOT NULL`. |
| `changed_by` | `text` | Owner identity string within the owner boundary; never a secret. |
| `note` | `varchar(1000)` | optional owner note captured at transition. |
| `calendar_event_id` | `varchar(1024)` | snapshot of the tracked id at that moment (for reconciliation). |
| `changed_at` | `timestamptz` | `NOT NULL DEFAULT now()`. |

Rules: append-only (no UPDATE/DELETE granted to the runtime role, §5). The
transition-legality matrix itself is enforced in the service; the DB records the
result. A DB-level "only legal edges" assertion is possible but rejected as
over-engineering for the pilot; flagged as an option.

## 3. Indexes, uniqueness, helpers

- **Idempotency**: `CREATE UNIQUE INDEX ... ON orders.order_request (client_ref)
  WHERE client_ref IS NOT NULL;` — supports replay-safe `POST` from
  `order-api.md §4.3`. Consider a retention window after which old `client_ref`
  values may be released (policy TBD); for the pilot the index is permanent.
- **Owner list query**: `CREATE INDEX ... ON orders.order_request (status,
  created_at DESC);` for filtered, newest-first paging.
- **updated_at trigger**: a small plpgsql trigger sets `updated_at = now()` and,
  when `status` changed, `status_changed_at = now()`. Trigger function lives in
  the `orders` schema and is owned by the migration role.

## 4. Date/time storage decisions

- **Business timezone**: `America/Los_Angeles` (confirmed).
- `needed_date` is stored as `date`: it is a *calendar day* in Pacific Time,
  with no implied wall-clock time. This deliberately avoids storing a TZ-naive
  timestamp that could shift across DST. When a concrete calendar event time is
  needed, the service composes `needed_date` + a configured PT wall-clock time
  and converts to a proper `timestamptz` using the IANA zone (DST-aware). That
  composed instant is what goes to Google; it is not stored as a separate column
  in the pilot (derivable).
- All audit/timestamp columns are `timestamptz` (UTC instants). Reporting in PT
  converts at read time via `AT TIME ZONE 'America/Los_Angeles'`.
- The session `timezone` GUC must not be relied upon for correctness; the code
  always passes explicit zones. Flagged as a review check.

## 5. Roles and least privilege

Two logical database roles (names illustrative):

- `kb_orders_runtime` — used by the application.
  - `SELECT`, `INSERT`, `UPDATE` on `orders.order_request`.
  - `SELECT`, `INSERT` on `orders.order_status_audit` (**no UPDATE/DELETE** —
    append-only).
  - No DDL, no `TRUNCATE`, no ownership of tables.
- `kb_orders_migrator` — used only by the migration tool during an approved
  migration window.
  - Owns the `orders` schema (or has `CREATE`/`ALTER` rights on it).
  - Applies versioned migrations; creates/alters tables, indexes, triggers.
  - Not used by the running application at request time.

Provisioning these roles and any database is an **infrastructure action outside
this milestone** and requires separate operator approval. This document only
specifies the contract; it does not create roles or databases.

## 6. Versioned migration plan

Approach: forward-only, ordered, checksummed SQL migrations applied by a
migration tool (candidate: Flyway — see `service-scaffold-plan.md`; alternative:
plain numbered `.sql` scripts run by the service at startup behind a flag). Each
migration is a single, reviewed, idempotent-at-the-tool-level step recorded in a
history table.

Proposed migration sequence (logical, not executable here):

1. `V1__create_schema.sql` — `CREATE SCHEMA orders;` and grant scaffolding
   comments. (Role grants themselves are provisioned by infra, referenced here
   for completeness.)
2. `V2__create_order_request.sql` — table + CHECKs + default status `'new'`.
3. `V3__create_order_status_audit.sql` — audit table + FK.
4. `V4__add_indexes.sql` — unique `client_ref` partial index + list index.
5. `V5__add_updated_at_trigger.sql` — trigger function + trigger.
6. `V6__add_calendar_columns.sql` — `calendar_event_id`, `calendar_sync_state`
   (+ its CHECK) and the `chk_event_only_when_accepted_family` constraint.
   Kept separate so the calendar concern is a distinct, reversible-by-new-migration step.

State-machine evolution path (future): because status is `text`+CHECK, changing
the allowed set is `ALTER TABLE ... DROP CONSTRAINT chk_status; ALTER TABLE ...
ADD CONSTRAINT chk_status CHECK (status IN (...));` wrapped so existing rows
still satisfy the new set. If a rename is ever needed, a data-carrying
`UPDATE` runs in the same migration before re-adding the CHECK. This is exactly
why `text`+CHECK was chosen over a native enum (§2.1).

Migration safety rules carried from `workflow.md`:

- Never mutate production data from a client session; migrations run only in an
  approved infrastructure context against a named target.
- Every migration must be tested on a **fresh disposable database** before it
  is considered ready (test plan in §7). Application rollback does not roll back
  the database; document compatible-down behavior per migration.

## 7. Fresh-database test plan (stated, not executed)

To be run later in an approved environment against throwaway data only. Do not
run here. Steps:

1. Provision an empty disposable PostgreSQL instance (ephemeral, no real data).
2. Apply the full migration chain from `V1` forward; assert success and capture
   the resulting catalog (tables, columns, constraints, indexes, triggers).
3. Assert constraints reject bad data: blank `contact_name`; a row with neither
   reply channel; `calendar_event_id` set while `status='new'`; an out-of-set
   `status` value.
4. Insert synthetic requests (clearly fake PII) and exercise every legal state
   transition; assert audit rows are appended and `status_changed_at` updates;
   assert illegal transitions are refused at the service layer.
5. Replay an identical `client_ref` twice; assert the second insert is blocked
   by the unique index (idempotency holds at the storage layer).
6. Re-run migrations against a copy that already has data to confirm the
   upgrade path (esp. `V6` adding columns/CHECKs to a populated table) is safe.
7. Verify least privilege: connect as `kb_orders_runtime` and attempt DDL and an
   `UPDATE`/`DELETE` on the audit table; both must fail. Connect as migrator to
   apply a follow-up migration; it must succeed.
8. Record commands, PostgreSQL version, and results as evidence.

No command is defined yet because no toolchain/migration runner is approved; the
exact commands get recorded only after the scaffold milestone pins them
(`AGENTS.md` Commands section is intentionally empty until then).

## 8. Consistency notes for reviewers

- States match `order-api.md §5` exactly.
- `client_ref` uniqueness matches the idempotent-submit contract.
- `calendar_event_id` + `calendar_sync_state` support create-once/update-many and
  the async-acceptance policy in `order-api.md §6`.
- PT date handling matches `order-api.md §4.1`/`§6`.
- Role split matches `workflow.md` ("separate runtime and migration authority").
