-- V1: schema container for the order-intake domain (order-schema.md §2, §6.1).
-- Role grants are provisioned by infrastructure, not by migrations
-- (order-schema.md §5); a disposable test DB provisions its own roles.
CREATE SCHEMA IF NOT EXISTS orders;
COMMENT ON SCHEMA orders IS 'Kyllo Bakes order-intake domain (private; never public).';
