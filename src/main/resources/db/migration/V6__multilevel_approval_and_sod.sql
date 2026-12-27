-- Slice 3: Alcada multinivel (IT_MANAGER / IT_DIRECTOR) e Segregacao de Funcoes (SoD)

ALTER TABLE purchase_orders
    ADD COLUMN required_approver_role VARCHAR(30)
        CHECK (required_approver_role IS NULL OR required_approver_role IN ('IT_MANAGER', 'IT_DIRECTOR')),
    ADD COLUMN approved_by VARCHAR(120),
    ADD COLUMN approved_role VARCHAR(30)
        CHECK (approved_role IS NULL OR approved_role IN ('IT_MANAGER', 'IT_DIRECTOR'));
