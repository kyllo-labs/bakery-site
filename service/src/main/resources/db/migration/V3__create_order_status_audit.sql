-- V3: orders.order_status_audit, append-only (order-schema.md §2.3, §6.3).
-- Append-only is enforced by role privileges (§5): the runtime role gets no
-- UPDATE/DELETE on this table. Provisioning happens outside migrations.
CREATE TABLE orders.order_status_audit (
    id               bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    order_request_id uuid           NOT NULL REFERENCES orders.order_request (id) ON DELETE RESTRICT,
    from_status      text           NULL,
    to_status        text           NOT NULL,
    changed_by       text           NOT NULL,
    note             varchar(1000)  NULL,
    calendar_event_id varchar(1024) NULL,
    changed_at       timestamptz    NOT NULL DEFAULT now()
);
