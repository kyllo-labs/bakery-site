# Planning handoff

> Updated 2026-10-09. Read with `AGENTS.md`, `brief.md`, `acceptance.md`, and
> `workflow.md`. This packet transfers decisions, not implementation approval.

## Next task

**Current (2026-12-27):** **M3 (order-intake vertical slice) merged** to main
2026-12-26 (fast-forward of `pilot/m3-order-intake`, controller-reviewed; 76
unit + 17 integration green reproduced controller-side on PG 18). **M3b
(containerization) closed** 2026-12-27 — see `decisions.md`. Next candidates:
M4 real adapters (Google Calendar + email alert — gated on the owner's D1
contact decision) and the frontend D1 preview (gated on owner sign-off: menu
currency, public contact, photo rights). Read `docs/decisions.md` before
touching the calendar flow (option B is binding).

*Historical (October):*
Inspect the supplied menu locally, then propose the pilot brief, mobile design,
and custom-order/calendar workflow for approval. Do not scaffold, deploy, create
accounts, change WordPress, or write real calendar events yet.

Completed 2026-10-09: (a) menu text extracted locally (no external service, original
unchanged); (b) the approval-gated local PDF tooling (Poppler + Playwright) was
installed and the full menu inspected — all 7 pages rendered and embedded images
inventored (logo + five photo collages = 42 captioned panels). Findings are
recorded in `docs/menu-review.md` and `docs/local-tooling.md`. Remaining intake
work: owner confirmation of menu content, public contact details, and asset usage
rights — the collages include third-party character/team/brand themes and customer
names. No design or architecture decisions are finalized yet.

## Reference status

- Original phone filename: `Kyllobakes_Menu (1).pdf`.
- Prepared local filename: `reference/menu.pdf` (ignored by Git).
- This file lives in the canonical checkout; a new Git worktree does not copy
  ignored references. Resolve the canonical source path before reading it.
- Size: **59,673,319 bytes**.
- SHA-256: `d7e339580b966b454f94680e582f483e1c3327f172f65b5655fb67a49da4b7cb`.
- Upload reached OpenCode successfully after a runtime upload-directory repair.
- The native file reader still cannot ingest it (20 MiB ingestion limit), but the
  locally installed Poppler tooling bypasses that for inspection: pages, products,
  prices, colors, photographs, and the 7-page count are all read and recorded in
  `docs/menu-review.md` and `docs/local-tooling.md`.
- (Historical, early 2026-10-09) the environment initially had no Poppler commands or
  Python PDF/image libraries, and processing paused when the operator requested a
  separate project. The Poppler + Playwright install then followed as a separate,
  approval-gated task (no external conversion service; original preserved).
- 2026-10-09 update (text layer): a standard-library-only, in-process inspection
  (no installed packages, no network, no external service) extracted the full text
  layer using the PDF's own cross-reference table. The page logo, photographs, and
  rendered colors were still uninspected at that point (embedded RGB bitmaps ~49 MB
  decoded).
- 2026-10-09 update (rendering, tooling now installed): approval-gated local Poppler
  (22.12.0-2+deb12u3) plus locked Playwright 1.58.0 were provisioned with no external
  service and the original preserved. All 7 pages rendered at 1600px and read;
  `pdfimages` confirmed a 1536² logo plus five collages (42 captioned photo panels),
  including third-party character/team/brand themes. See `docs/local-tooling.md`. The
  earlier in-process method was file-specific (plain xref only; no compressed object
  streams) and is superseded for this file by the Poppler path.
- Convert/extract locally only through an approved, verified tool path. Do not
  send the menu to external conversion services or rename it to bypass limits.
- Preserve the original. Any extracted/rendered reference stays under ignored
  `reference/` until rights, publication, and optimized asset choices are agreed.

## Decisions to carry forward

Kyllo Bakes is the confirmed name. Contact options, custom-order requests, and
owner calendar tracking are required directions. React/TypeScript is preferred;
Kotlin/PostgreSQL are preferred if required. Frameworks, rendering, hosting,
calendar provider, service area, fulfillment policy, and model routes are open.
Leave the existing WordPress site untouched. Use frontier planning and local
Qwen for implementation/testing/routine review; run up to 4 local children in
parallel on the dual-fast route (route-aware soft cap in the trusted-client
guardrails, 2026-10-09).

Confirmed 2026-10-09 (planning decisions, not implementation approval):
- Service area: Puyallup, Washington; all orders local pickup; no shipping.
- Timezone: Pacific Time (`America/Los_Angeles`) for the business and for
  customer-facing dates and Google Calendar events.
- Custom-order workflow: a guest form (name, reply contact, needed date,
  product/size/servings, flavor preferences, design notes) saves a private
  request; the owner gets an email alert; the request is not a booking.
  The owner reviews each request and marks it accepted, rescheduled,
  cancelled, or declined.
- Calendar: Google Calendar. A private event (no public publication, no
  customer invitations) is created automatically only when the owner accepts
  an order; reschedule/cancel updates the same tracked event; a stored event
  ID prevents duplicate creation on retry.
- Public contact channels: owner-approved business email and a text-message
  link that opens the customer's own messaging app. No automated SMS in the
  pilot. Actual numbers/addresses and the alert destination are unconfirmed.
- PDF tooling (done 2026-10-09): approval-gated local Poppler 22.12.0-2+deb12u3
  plus locked Playwright 1.58.0 installed and verified (all 7 pages rendered, no
  external service, original preserved). No broad Python/shell auto-allow;
  revalidate the tool path after any base-image/OS change.
- The menu content extracted 2026-10-09 is recorded in `docs/menu-review.md`;
  the owner has not yet confirmed that it is current, complete, or cleared for
  publication.

## Setup versus availability

The setup packet prepares an independent repository at the agreed host path.
The dedicated client-source parent needs one host-side activation, after which
OpenCode can initialize this repo from chat without another recreate. Actual
mount access, project discovery, and worktree creation need verification. No source remote,
frontend/backend scaffold, live preview, database, account, or service exists.
Backup coverage for the new source path and ignored reference is not enrolled.

## Suggested first prompt

"Read AGENTS.md and docs/handoff.md. Stay in intake/planning. Inspect
reference/menu.pdf locally, propose the Kyllo Bakes brief and mobile design,
and clarify the custom-order/calendar workflow. Do not scaffold or deploy yet."
