-- Slice 1: Catalogo tipado de TI, precificacao/TCV deterministico e blindagem de idempotencia

CREATE TABLE catalog_items (
    id BIGSERIAL PRIMARY KEY,
    item_name VARCHAR(200) NOT NULL,
    category VARCHAR(30) NOT NULL CHECK (category IN ('HARDWARE', 'PERIPHERAL', 'SAAS', 'CLOUD', 'SERVICE')),
    capability_key VARCHAR(100) NOT NULL,
    billing_cycle VARCHAR(20) NOT NULL CHECK (billing_cycle IN ('ONE_TIME', 'MONTHLY', 'ANNUAL')),
    data_classification VARCHAR(30) NOT NULL CHECK (data_classification IN ('PUBLIC', 'INTERNAL', 'CONFIDENTIAL', 'RESTRICTED_PII')),
    sanctioned BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT NOW()
);

CREATE UNIQUE INDEX uk_catalog_items_lower_name ON catalog_items (LOWER(TRIM(item_name)));

-- Seed de catalogo para itens existentes nas migrations V2 e V3
INSERT INTO catalog_items (item_name, category, capability_key, billing_cycle, data_classification, sanctioned) VALUES
    ('mouse sem fio', 'PERIPHERAL', 'peripheral_mouse', 'ONE_TIME', 'INTERNAL', TRUE),
    ('monitor 27 polegadas', 'HARDWARE', 'hardware_monitor', 'ONE_TIME', 'INTERNAL', TRUE),
    ('notebook', 'HARDWARE', 'hardware_laptop', 'ONE_TIME', 'INTERNAL', TRUE),
    ('licenca de software', 'SAAS', 'saas_general', 'MONTHLY', 'INTERNAL', TRUE),
    ('cabo HDMI', 'PERIPHERAL', 'peripheral_cable', 'ONE_TIME', 'INTERNAL', TRUE),
    ('kit limpeza ti', 'PERIPHERAL', 'peripheral_cleaning', 'ONE_TIME', 'INTERNAL', TRUE),
    ('webcam hd', 'PERIPHERAL', 'peripheral_webcam', 'ONE_TIME', 'INTERNAL', TRUE),
    ('estacao dock usb', 'HARDWARE', 'hardware_dock', 'ONE_TIME', 'INTERNAL', TRUE);

-- Vincular quotes ao catalog_items e ampliar precisao monetaria
ALTER TABLE quotes ADD COLUMN catalog_item_id BIGINT REFERENCES catalog_items(id);
ALTER TABLE quotes ALTER COLUMN unit_price TYPE NUMERIC(14, 2);

UPDATE quotes q
SET catalog_item_id = c.id
FROM catalog_items c
WHERE LOWER(TRIM(q.item_name)) = LOWER(TRIM(c.item_name));

ALTER TABLE quotes ALTER COLUMN catalog_item_id SET NOT NULL;
ALTER TABLE quotes ADD CONSTRAINT uk_quotes_supplier_catalog_item UNIQUE (supplier_id, catalog_item_id);

-- Garantir >= 3 cotacoes ACTIVE para 'notebook'
INSERT INTO quotes (supplier_id, catalog_item_id, item_name, unit_price, delivery_days)
SELECT s.id, c.id, 'notebook', q.unit_price, q.delivery_days
FROM (VALUES
    ('InforExpress', 6450.00, 4),
    ('MegaTI', 6600.00, 6)
) AS q(supplier_name, unit_price, delivery_days)
JOIN suppliers s ON s.name = q.supplier_name
JOIN catalog_items c ON LOWER(TRIM(c.item_name)) = 'notebook'
ON CONFLICT (supplier_id, catalog_item_id) DO NOTHING;

-- Evolucao de purchase_orders para Fase 1/2 e precisao NUMERIC(14, 2)
ALTER TABLE purchase_orders
    ALTER COLUMN rejection_reason TYPE TEXT,
    ALTER COLUMN total_amount TYPE NUMERIC(14, 2),
    ADD COLUMN catalog_item_id BIGINT REFERENCES catalog_items(id),
    ADD COLUMN unit_price NUMERIC(14, 2) NOT NULL DEFAULT 0,
    ADD COLUMN expense_type VARCHAR(20) CHECK (expense_type IS NULL OR expense_type IN ('CAPEX', 'OPEX')),
    ADD COLUMN max_delivery_days INTEGER,
    ADD COLUMN rule_triggered VARCHAR(100);

-- Suporte a replay JSON do agente em idempotency_keys
ALTER TABLE idempotency_keys
    ADD COLUMN response_payload TEXT;
