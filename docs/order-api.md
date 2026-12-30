# Order-intake REST contract (design)

> Status: **proposed design**, M2a. Not implementation, not approval to build.
> Derived from the confirmed 2026-10-09 decisions in `docs/handoff.md` and
> `docs/brief.md`: Puyallup WA, local pickup only, Pacific Time
> (`America/Los_Angeles`), guest order form, owner-managed states, Google
> Calendar event created **only on acceptance**. Companion artifacts:
> `docs/order-schema.md` (persistence) and `docs/service-scaffold-plan.md`
> (service structure). Where this document names a field it uses neutral
> vocabulary only; no menu prices, brand names, or product lines are copied
> here (see Boundaries in the builder brief).

## 1. Purpose and scope

A single vertical slice: a customer submits a custom-order **request** through
a public guest form; the request is stored privately; the owner is alerted by
email; the owner reviews requests and moves each through a small state
machine; a private Google Calendar event is created **only** when the owner
accepts. No availability, quote, price, deposit, or booking is ever promised
by this API.

Out of scope for this slice (per `brief.md`): customer accounts, payments,
checkout, automated SMS, public calendar publication, shipping/delivery, CMS.

## 2. Actors and trust boundaries

| Actor | Access | Notes |
|---|---|---|
| Guest (customer) | Create one request; receive a submission receipt. | No read access to any request afterward, including their own. State changes are communicated off-system (owner replies by email/text). |
| Owner | List and view requests; transition state. | Authenticated. The exact auth mechanism is a scaffold/hosting decision, not defined here; the contract assumes an authenticated-owner boundary exists. |
| System | Sends the owner alert; creates/updates the tracked calendar event. | Side effects run server-side only. |

There is deliberately **no guest read endpoint**: exposing "your request status"
would require identifying a guest and would widen PII exposure for no agreed
benefit. If the owner later wants a status link, that is a new decision.

## 3. Resource model

One aggregate: **Order Request**.

Logical fields (storage types live in `order-schema.md`):

| Field | Meaning | Required |
|---|---|---|
| `id` | Opaque identifier (UUIDv7 recommended) | system |
| `status` | One of the states in §5 | system |
| `contactName` | Name to reply to | yes |
| `replyContact` | Email or phone the owner replies on | yes (at least one channel) |
| `neededDate` | Customer's needed date, a **calendar date in Pacific Time** (no time-of-day implied) | yes |
| `productSummary` | Free-text product/size/servings as stated by the customer | yes |
| `flavorPreferences` | Free-text flavor preferences | no |
| `designNotes` | Free-text design notes | no |
| `createdAt`, `updatedAt` | Audit timestamps (UTC instants) | system |
| `calendarEventId` | Tracked Google Calendar event id, set only after acceptance succeeds | system |

`productSummary` is intentionally free text for the pilot: the menu is not yet
owner-confirmed as current/complete/cleared (`handoff.md`, `acceptance.md`), so
the contract must not hard-code a product catalogue, sizes, or prices.

## 4. Endpoints

All request/response bodies are `application/json; charset=utf-8`. Dates in
bodies use ISO-8601. `neededDate` is a bare calendar date (`YYYY-MM-DD`) whose
zone is defined as Pacific Time by contract, never inferred from the client's
device clock.

### 4.1 Guest submission

`POST /api/order-requests`

Request body:

```json
{
  "contactName": "string",
  "replyEmail": "string?",
  "replyPhone": "string?",
  "neededDate": "YYYY-MM-DD",
  "productSummary": "string",
  "flavorPreferences": "string?",
  "designNotes": "string?",
  "clientRef": "opaque string (idempotency key)"
}
```

Validation (server-authoritative; client hints are advisory only):

- `contactName`: 1–120 chars after trim; non-empty.
- At least one of `replyEmail` / `replyPhone` must be present and well-formed.
  `replyEmail` basic RFC-5322-shape check; `replyPhone` normalized to E.164
  where possible. Exact validation strictness is a scaffold decision.
- `neededDate`: valid calendar date; must be today-or-later **in
  America/Los_Angeles**; reject obviously impossible far-future values via a
  configurable horizon (default proposed: 365 days). No lead-time minimum is
  enforced because none is owner-confirmed.
- `productSummary`: 1–500 chars; required.
- `flavorPreferences`, `designNotes`: optional, ≤ 1000 chars each.
- Unknown fields are rejected (strict parsing) to catch client drift.

Success responses:

- `201 Created` on first acceptance of a `clientRef`. Body is a minimal receipt:
  ```json
  { "reference": "<id>", "receivedAt": "<ISO instant>", "status": "new" }
  ```
  The receipt echoes **no** stored PII back and promises nothing.
- `200 OK` with the same-shaped receipt when a repeated `clientRef` replays an
  already-stored submission (idempotent submit, see §4.3). The response must be
  indistinguishable enough that replay cannot be used to enumerate other
  submissions.

Error semantics (uniform envelope):

```json
{
  "error": {
    "code": "validation_failed | rate_limited | too_large | unsupported",
    "message": "safe, human-readable, no internal detail",
    "fields": [ { "field": "neededDate", "issue": "must_be_future_pt" } ]
  }
}
```

- `400 validation_failed` — per-field issues listed; no data stored.
- `413 too_large` — body exceeds the configured max size.
- `429 rate_limited` — abuse control tripped (§4.3); include `Retry-After`.
- `5xx` — generic failure; the client may retry with the **same** `clientRef`.
  The server must not double-store on such a retry.

The success message shown to the customer must state plainly that this is a
request, not a confirmation, and that the owner will reply using the contact
provided. No availability, price, or slot is implied.

### 4.2 Owner view and transitions

Owner endpoints (authenticated-owner boundary only):

- `GET /api/order-requests?status=&page=&size=` → paginated list, newest first.
  List items are minimal: `id`, `status`, `contactName`, `neededDate`,
  `createdAt`. Full detail is only on the single-request read.
- `GET /api/order-requests/{id}` → full detail incl. all free-text fields and
  `calendarEventId` presence (not the raw event contents).
- `POST /api/order-requests/{id}/transitions` with body
  `{ "to": "accepted | rescheduled | cancelled | declined", "note": "string?" }`.

Response codes: `200` on a legal transition (returns the updated order
detail — a superset of the summary fields, including `calendarSyncState` per
`decisions.md` 2026-12-15 conditions 1–2);
`409 conflict` on an illegal transition (body names the current state and the
allowed targets); `404` for unknown id (owner-only, so existence disclosure is
acceptable inside the owner boundary).

Transition side effects (detailed in §6):

- `→ accepted`: enqueue/perform calendar event creation; store returned
  `calendarEventId`; if creation fails, the transition outcome is defined in
  §6.3.
- `→ rescheduled`: update the same tracked event's date/time; requires a new
  `neededDate` supplied via the transition note or a dedicated field (scaffold
  decision) so the event can be moved.
- `→ cancelled`: update/mark the tracked event accordingly.
- `→ declined`: no calendar effect (an order was never accepted, so no event
  should exist).

### 4.3 Idempotency and abuse controls

- **Idempotent submit**: `clientRef` is a client-generated opaque key
  (UUID). The server enforces uniqueness per recent window; a repeat returns
  the original result instead of storing a second request. Backed by the
  unique constraint described in `order-schema.md`.
- **Rate limiting**: per-source-identity (client IP behind the proxy, plus a
  coarse global ceiling) with a small burst allowance. Limits are configuration,
  not hard-coded. On breach: `429` + `Retry-After`, and the submission is not
  stored.
- **Payload caps**: strict body-size and per-field length limits (§4.1) to
  blunt oversized posts.
- **Anti-enumeration**: receipts and errors reveal nothing about whether any
  other request exists; there is no guest lookup endpoint at all.
- Optional, deferred to a later milestone: a proof-of-work/CAPTCHA-style gate
  or honeypot field. Not assumed here.

## 5. State machine

States (business meaning; DB representation in `order-schema.md`):

| State | Meaning | Terminal? |
|---|---|---|
| `new` | Submitted, awaiting owner review | no |
| `accepted` | Owner agreed to fulfill; calendar event tracked | no |
| `rescheduled` | Accepted order whose needed date changed; same event updated | no |
| `cancelled` | Order was accepted then called off; event updated | yes |
| `declined` | Owner declined; never became an accepted order | yes |

Allowed transitions:

| From \ To | new | accepted | rescheduled | cancelled | declined |
|---|---|---|---|---|---|
| **new**        | —   | ✅ | ❌ | ✅¹ | ✅ |
| **accepted**   | ❌  | —  | ✅ | ✅ | ❌² |
| **rescheduled**| ❌  | ✅³| —  | ✅ | ❌² |
| **cancelled**  | ❌  | ❌ | ❌ | —  | ❌ |
| **declined**   | ❌  | ❌ | ❌ | ❌ | —  |

¹ `new → cancelled` covers a customer withdrawing before review; treated as a
silent close with no calendar effect (no event existed).
² Declining an already-accepted/rescheduled order is modeled as `cancelled`,
not `declined`, because a tracked event may exist and must be handled.
³ Re-confirming a reschedule target re-enters `accepted` (or stays
`rescheduled`); either is legal from `rescheduled`.

Rules:

- Only the table's ✅ edges are permitted; everything else is `409`.
- Every transition writes an audit record (`order-schema.md`).
- A request may not skip `accepted` on the path to a calendar event; the event
  is created exactly once, on the first successful `→ accepted`.

## 6. Google Calendar side-effects

Provider: **Google Calendar** (confirmed). Semantics:

- **Create only on acceptance.** No event exists while a request is `new` or
  `declined`. Event creation is triggered by the first successful
  `new → accepted`.
- **Private event only.** The event is on the owner's calendar with default
  (private) visibility, no public sharing, and **no attendees/invitations** —
  customers are never invited. Event text carries the minimum needed for the
  owner to identify the order; it must not embed more customer PII than the
  owner needs (see §7).
- **Same tracked event across its life.** `rescheduled` updates the existing
  event's date/time; `cancelled` updates/marks the same event. The service
  stores the provider `calendarEventId` at creation and always patches that id.
- **Duplicate prevention on retry.** Because creation is retried on transient
  failure, the stored `calendarEventId` is the guard: if it is already set, the
  service updates rather than creates. Combined with idempotent create (a
  stable external key derived from the order id), a crash between "create" and
  "store id" is reconciled by looking up the keyed event before creating again.
- **Pacific Time.** Event times are constructed in `America/Los_Angeles` with
  the correct UTC offset for the target date (DST-aware). `neededDate` is a PT
  calendar date; the concrete event time-of-day is an owner/scaffold choice,
  defaulted consistently and recorded.
- **Loss of provider access.** If the calendar call fails, the order state and
  the intent to have an event are persisted so a later reconciliation/retry can
  finish the job; the owner-facing UI must show that the event is pending/failed
  rather than silently claiming success.

### 6.3 Acceptance-with-calendar-failure policy (DECIDED — option B)

Two candidate behaviors were considered:

- (A) Transition to `accepted` only if the event is created (strong coupling);
  otherwise stay `new` and surface the error to the owner.
- (B) Commit `accepted` immediately; treat event creation as an async,
  retryable side-effect with a visible "event pending/failed" indicator.

**Resolved 2026-12-15: option B is the contract.** See `decisions.md` for the
decision and its conditions (pending/failed badge is part of the accept-action
DoD). (B) keeps the owner's action durable and matches the retry/idempotency
design.

## 7. Privacy rules

Hard requirements for this slice:

- Customer PII (name, reply email/phone, notes) never appears in:
  - public pages or any unauthenticated response,
  - application logs (log request ids and outcomes, not PII values),
  - frontend/client bundles,
  - another customer's view (there is no cross-customer read path at all).
- The **owner alert email** content is minimal: enough to know a request
  arrived and how to open/respond to it (e.g., reference id + needed date +
  "log in to review"), avoiding wholesale PII duplication in mail transport
  wherever practical. Exact wording is a later copy decision.
- Calendar events carry minimal PII and are never publicly published or shared.
- Secrets, tokens, and connection strings never enter responses, logs, or
  fixtures (also enforced by repo guardrails).

## 8. Non-goals / explicit disclaimers

- This API does not confirm availability, capacity, price, or timing.
- It does not authenticate guests or provide guest self-service status.
- It does not decide hosting, auth mechanism, TLS, or deployment — those are
  separately approved infrastructure concerns outside this milestone.

## 9. Consistency notes for reviewers

- States here map 1:1 to the CHECK/enum in `order-schema.md`.
- `clientRef` idempotency maps to the unique index in `order-schema.md`.
- `calendarEventId` create-once/update-many maps to the stored column and the
  audit columns in `order-schema.md`.
- All PT handling matches the storage decisions in `order-schema.md`.
