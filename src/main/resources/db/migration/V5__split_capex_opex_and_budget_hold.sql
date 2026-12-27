-- Slice 2: Orcamentos separados (CAPEX/OPEX) e Budget Hold (reserved_budget)

ALTER TABLE budgets DROP CONSTRAINT budgets_department_key;

ALTER TABLE budgets
    ALTER COLUMN available_budget TYPE NUMERIC(14, 2),
    ADD COLUMN expense_type VARCHAR(20),
    ADD COLUMN total_budget NUMERIC(14, 2),
    ADD COLUMN reserved_budget NUMERIC(14, 2),
    ADD COLUMN spent_budget NUMERIC(14, 2);

-- Migrar linha existente de TI para OPEX (20.000,00)
UPDATE budgets
SET expense_type = 'OPEX',
    total_budget = 20000.00,
    reserved_budget = 0.00,
    spent_budget = 0.00,
    available_budget = 20000.00
WHERE UPPER(department) = 'TI';

-- Inserir bucket CAPEX para TI (50.000,00)
INSERT INTO budgets (department, expense_type, total_budget, reserved_budget, spent_budget, available_budget)
VALUES ('TI', 'CAPEX', 50000.00, 0.00, 0.00, 50000.00);

ALTER TABLE budgets
    ALTER COLUMN expense_type SET NOT NULL,
    ALTER COLUMN total_budget SET NOT NULL,
    ALTER COLUMN reserved_budget SET NOT NULL,
    ALTER COLUMN spent_budget SET NOT NULL,
    ADD CONSTRAINT uk_budgets_department_expense_type UNIQUE (department, expense_type),
    ADD CONSTRAINT chk_budgets_expense_type CHECK (expense_type IN ('CAPEX', 'OPEX')),
    ADD CONSTRAINT chk_budgets_non_negative CHECK (
        total_budget >= 0 AND reserved_budget >= 0 AND spent_budget >= 0 AND available_budget >= 0
    ),
    ADD CONSTRAINT chk_budgets_invariant CHECK (
        reserved_budget + spent_budget + available_budget = total_budget
    );

-- Migrar purchase_orders.budget_debited para budget_state
ALTER TABLE purchase_orders
    ADD COLUMN budget_state VARCHAR(20);

UPDATE purchase_orders
SET budget_state = CASE WHEN budget_debited THEN 'DEBITED' ELSE 'NONE' END;

ALTER TABLE purchase_orders
    ALTER COLUMN budget_state SET NOT NULL,
    ALTER COLUMN budget_state SET DEFAULT 'NONE',
    ADD CONSTRAINT chk_po_budget_state CHECK (budget_state IN ('NONE', 'RESERVED', 'DEBITED', 'RELEASED')),
    DROP COLUMN budget_debited;
