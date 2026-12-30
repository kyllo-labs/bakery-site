-- V2: orders.order_request (order-schema.md §2.2, §6.2).
-- `text` + CHECK for status (deliberate, §2.1). Calendar columns arrive in V6.
CREATE TABLE orders.order_request (
    id                 uuid          PRIMARY KEY,
    status             text          NOT NULL DEFAULT 'new',
    contact_name       varchar(120)  NOT NULL,
    reply_email        varchar(320)  NULL,
    reply_phone        varchar(32)   NULL,
    needed_date        date          NOT NULL,
    product_summary    varchar(500)  NOT NULL,
    flavor_preferences varchar(1000) NULL,
    design_notes       varchar(1000) NULL,
    client_ref         uuid          NULL,
    created_at         timestamptz   NOT NULL DEFAULT now(),
    updated_at         timestamptz   NOT NULL DEFAULT now(),
    status_changed_at  timestamptz   NULL,
    CONSTRAINT chk_status
        CHECK (status IN ('new', 'accepted', 'rescheduled', 'cancelled', 'declined')),
    CONSTRAINT chk_contact_name
        CHECK (length(trim(contact_name)) > 0),
    CONSTRAINT chk_reply_channel
        CHECK (reply_email IS NOT NULL OR reply_phone IS NOT NULL),
    CONSTRAINT chk_product_summary
        CHECK (length(trim(product_summary)) > 0)
);
-- PII note (§2.2): contact_name/reply_*/flavor/design columns are customer PII
-- and live only in this private table; never copied to public read models or logs.
