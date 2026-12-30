-- DISPOSABLE TEST PROVISIONING — run ONLY against a throwaway database.
-- Production role provisioning is an infrastructure action (order-schema.md
-- §5) and is deliberately NOT part of the migration chain or this project's
-- runnable set; this file exists so the M2b DoD item 8 (least-privilege
-- exercised in a disposable DB) can demonstrate the contract.
--
-- Role creation (CREATE ROLE / CREATE DATABASE) runs first as a bootstrap
-- superuser; these grants run as the MIGRATOR role after `./gradlew migrate`.

-- Runtime role: DML on the order table only, append-only on the audit table.
GRANT USAGE ON SCHEMA orders TO kb_orders_runtime;
GRANT SELECT, INSERT, UPDATE ON orders.order_request TO kb_orders_runtime;
GRANT SELECT, INSERT ON orders.order_status_audit TO kb_orders_runtime;

-- Identity columns need sequence write access for audit INSERTs without ids.
GRANT UPDATE ON orders.order_status_audit_id_seq TO kb_orders_runtime;

-- The Flyway history table belongs to the migrator; runtime gets nothing.
REVOKE ALL ON ALL TABLES IN SCHEMA orders FROM PUBLIC;
GRANT SELECT, INSERT, UPDATE ON orders.order_request TO kb_orders_runtime;
GRANT SELECT, INSERT ON orders.order_status_audit TO kb_orders_runtime;
