-- V6: calendar tracking columns (order-schema.md §2.2, §6.6).
-- Kept as its own migration so the calendar concern is a distinct step that
-- a follow-up migration can roll forward. Supports the option-B acceptance
-- policy (decisions.md 2026-12-15): state + intent persist at acceptance and
-- the reconciler finishes the mirror asynchronously.
ALTER TABLE orders.order_request
    ADD COLUMN calendar_event_id    varchar(1024) NULL,
    ADD COLUMN calendar_sync_state  text NOT NULL DEFAULT 'none';

ALTER TABLE orders.order_request
    ADD CONSTRAINT chk_calendar_sync_state
    CHECK (calendar_sync_state IN ('none', 'pending', 'synced', 'failed'));

-- An event id must never exist for new/declined; a cancelled order may retain
-- its id for audit (order-schema.md §2.2 chk_event_only_when_accepted_family).
ALTER TABLE orders.order_request
    ADD CONSTRAINT chk_event_only_when_accepted_family
    CHECK (calendar_event_id IS NULL OR status IN ('accepted', 'rescheduled', 'cancelled'));
