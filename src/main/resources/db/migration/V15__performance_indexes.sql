-- Performance indexes (PROCU-51 / RN-02)
-- Note: Flyway executes migrations inside a transaction, so CREATE INDEX CONCURRENTLY is omitted.
-- For very large production tables, consider creating these indexes manually CONCURRENTLY before deploy.

-- Remove index strictly covered by idx_agent_conversations_owner_updated_id (V14)
DROP INDEX IF EXISTS idx_agent_conversations_owner_updated;

CREATE INDEX IF NOT EXISTS idx_audit_logs_po_created
    ON audit_logs (purchase_order_id, created_at ASC, id ASC)
    WHERE purchase_order_id IS NOT NULL;

CREATE INDEX IF NOT EXISTS idx_audit_logs_requester_created
    ON audit_logs (LOWER(TRIM(requester)), created_at DESC, id DESC);

CREATE INDEX IF NOT EXISTS idx_audit_logs_created_desc
    ON audit_logs (created_at DESC, id DESC);

CREATE INDEX IF NOT EXISTS idx_quotes_catalog_item_supplier
    ON quotes (catalog_item_id, supplier_id);

CREATE INDEX IF NOT EXISTS idx_idempotency_keys_orphan_created
    ON idempotency_keys (created_at ASC)
    WHERE purchase_order_id IS NULL;

CREATE INDEX IF NOT EXISTS idx_po_created_desc
    ON purchase_orders (created_at DESC, id DESC);

CREATE INDEX IF NOT EXISTS idx_po_requester_created_desc
    ON purchase_orders (LOWER(TRIM(requester)), created_at DESC, id DESC);

CREATE INDEX IF NOT EXISTS idx_po_status_created_desc
    ON purchase_orders (status, created_at DESC, id DESC);

CREATE INDEX IF NOT EXISTS idx_internal_inventory_saas_avail
    ON internal_inventory (capability_key, inventory_type)
    WHERE available_quantity > 0;
