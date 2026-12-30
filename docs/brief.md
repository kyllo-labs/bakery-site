# Kyllo Bakes pilot brief

> Draft intake, 2026-10-08. Unknowns require owner confirmation.

## Confirmed direction

- Business name: **Kyllo Bakes**; this is the operator's wife's business.
- Create a separate React pilot alongside the existing WordPress site.
- Use the supplied menu and photos as content/design reference.
- Provide contact options and a way to request custom orders.
- Integrate with her calendar so she can track orders.
- Prefer React + TypeScript, Kotlin, and PostgreSQL when the latter two are
  required. Frontier planning; local Qwen implementation, tests, routine review.
- Run at most one delegated agent at a time.

## Not yet agreed

- Service area, pickup/delivery arrangements, audience, domain, hosting,
  maintenance owner, backup coverage, and launch expectations.
  Confirmed 2026-10-09: service area is Puyallup, Washington; all orders are
  local pickup; no shipping.
- Menu items, prices, categories, availability, dietary/allergen information,
  order lead times, deposits, cancellation terms, and licensed brand assets.
- Contact channels and public business contact details.
- Request fields, attachments, notifications, spam controls, review process,
  order states, and whether customers have accounts. Agreed for the pilot:
  a guest form (name, reply contact, needed date, product/size/servings,
  flavor preferences, design notes) saves a private request; the owner gets an
  email alert; the owner marks it accepted, rescheduled, cancelled, or declined;
  no customer accounts; no automated SMS; a text-message contact link opens the
  customer's own messaging app.
- Calendar: Google Calendar; Pacific Time (America/Los_Angeles); private events
  only (no public calendar, no customer invitations); a private event is created
  automatically only on owner acceptance, and reschedule/cancel update the same
  tracked event (a stored event ID prevents duplicates on retry). Calendar
  ownership/access is still to be set up and separately approved.
- Rendering strategy, Kotlin framework, SQL library, and need for a CMS.
- Exact model routes, chosen checkpoints' licenses, and client-data handling.

## Proposed first slice, not an approved scope

A mobile-first home/menu/contact experience plus custom-order requests and
owner order tracking. Confirmed 2026-10-09: a request requires the owner's
manual acceptance before any Google Calendar event is created (no guessed
fulfillment policy). Public contact is by owner-approved email plus a
text-message link (customer's own messaging app, not automated SMS); the owner
reviews a private request list with an email alert and marks each request
accepted, rescheduled, cancelled, or declined.

Payments, checkout, marketing automation, public calendar publication, and
WordPress replacement are not authorized by the current requirements.
