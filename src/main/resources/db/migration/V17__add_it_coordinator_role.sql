-- PROCU-59: Add IT_COORDINATOR role to purchase_orders approval role CHECK constraints
DO $$
DECLARE
    rec RECORD;
BEGIN
    FOR rec IN
        SELECT conname
        FROM pg_constraint
        WHERE conrelid = 'purchase_orders'::regclass
          AND contype = 'c'
          AND (
              pg_get_constraintdef(oid) LIKE '%required_approver_role%'
              OR pg_get_constraintdef(oid) LIKE '%approved_role%'
          )
    LOOP
        EXECUTE format('ALTER TABLE purchase_orders DROP CONSTRAINT %I', rec.conname);
    END LOOP;
END $$;

ALTER TABLE purchase_orders
    ADD CONSTRAINT chk_purchase_orders_required_approver_role
        CHECK (required_approver_role IS NULL OR required_approver_role IN ('IT_COORDINATOR', 'IT_MANAGER', 'IT_DIRECTOR')),
    ADD CONSTRAINT chk_purchase_orders_approved_role
        CHECK (approved_role IS NULL OR approved_role IN ('IT_COORDINATOR', 'IT_MANAGER', 'IT_DIRECTOR'));
