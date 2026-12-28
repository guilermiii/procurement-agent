ALTER TABLE purchase_orders
    ADD COLUMN hold_expires_at TIMESTAMPTZ NULL;

CREATE INDEX idx_purchase_orders_hold_expiry
    ON purchase_orders (hold_expires_at)
    WHERE status = 'PENDING_APPROVAL' AND budget_state = 'RESERVED' AND hold_expires_at IS NOT NULL;
