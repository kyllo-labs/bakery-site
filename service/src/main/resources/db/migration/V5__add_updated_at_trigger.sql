-- V5: updated_at / status_changed_at maintenance (order-schema.md §3, §6.5).
CREATE FUNCTION orders.touch_updated_at() RETURNS trigger
LANGUAGE plpgsql AS
$$
BEGIN
    IF NEW.status IS DISTINCT FROM OLD.status THEN
        NEW.status_changed_at := now();
    END IF;
    NEW.updated_at := now();
    RETURN NEW;
END;
$$;

CREATE TRIGGER trg_order_request_touch
    BEFORE UPDATE ON orders.order_request
    FOR EACH ROW
    EXECUTE FUNCTION orders.touch_updated_at();
