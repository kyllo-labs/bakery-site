-- V4: indexes (order-schema.md §3, §6.4).
-- Idempotent-submit guard (order-api.md §4.3): one order per non-null client_ref.
CREATE UNIQUE INDEX ux_order_request_client_ref
    ON orders.order_request (client_ref)
    WHERE client_ref IS NOT NULL;

-- Owner list query: filtered, newest-first paging.
CREATE INDEX ix_order_request_status_created
    ON orders.order_request (status, created_at DESC);
