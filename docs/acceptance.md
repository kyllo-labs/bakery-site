# Draft acceptance checklist

> All items are proposed and untested. Owner approval precedes implementation.
> Status as of 2026-10-09: original preserved and checksum-verified (see
> `handoff.md`); menu text layer extracted locally into `docs/menu-review.md`
> with an in-process, standard-library-only path; image/color inspection
> pending a separate, approval-gated PDF tooling task; owner confirmations
> pending.

## Intake and design

- [ ] Inspect the original menu locally using a verified extraction/rendering
  path; preserve the original and record page/text extraction limitations.
  - [x] Original preserved; SHA-256 matches the recorded checksum.
  - [x] Text layer extracted locally without any external service or installed
        package; extraction limitations recorded in `docs/menu-review.md`.
  - [ ] Render and inspect the page logo, photographs, and colors once local
        PDF tooling is installed and verified (separate approval task).
- [ ] Owner confirms menu content, prices, public contact details, service area,
  lead times, allergen wording, and use rights for supplied assets.
  - [x] Service area: Puyallup, WA; local pickup only; no shipping.
  - [x] Timezone: Pacific Time (America/Los_Angeles).
  - [ ] Menu content current/complete; brand names (e.g., "Reese's") cleared
        for public use; photograph usage rights confirmed.
  - [ ] Public email/phone numbers and owner alert destination confirmed.
- [ ] Approve the page map, mobile homepage/menu design, typography, colors,
  image use, and order-request journey against the supplied reference.
- [ ] Agree calendar provider, timezone, consent, notification destination,
  order states, event mapping, and duplicate/update/cancellation handling.

## Pilot behavior

- [ ] Contact actions use only the agreed channels and confirmed business
  details (owner-approved email; text-message link opens the customer's own
  messaging app; no automated SMS in the pilot).
- [ ] Custom-order form (name, reply contact, needed date, product/size/servings,
  flavor preferences, design notes) saves a private request and sends the agreed
  owner alert; clear success, validation, and failure states; no availability,
  quote, or booking is promised.
- [ ] Owner can review/track requests through the agreed workflow and mark each
  as accepted, rescheduled, cancelled, or declined.
- [ ] Google Calendar: a private event (no public publication, no customer
  invitations) is created only on owner acceptance; reschedule/cancel updates the
  same tracked event; a stored event ID prevents duplicate creation on retry.
- [ ] Customer information is not exposed in public pages, calendar feeds,
  client bundles, logs, or another customer's view.

## Quality and release

- [ ] Reproducible clean build and relevant tests have recorded commands/results.
- [ ] Phone and desktop layouts, keyboard/focus behavior, forms, and accessible
  content pass automated checks plus manual review.
- [ ] Preview uses synthetic orders and sandboxed notifications/integrations.
- [ ] Private preview and production have distinct state and credentials;
  unauthorized access and direct-port/alias bypasses are tested.
- [ ] Hosting, DNS/TLS, backups/restore, monitoring, owner access, and maintenance
  responsibilities are approved for the exact release candidate.
- [ ] Existing WordPress site/data are unchanged.
