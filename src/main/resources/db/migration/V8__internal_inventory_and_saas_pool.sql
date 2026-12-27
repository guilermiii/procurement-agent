-- Slice 5: Estoque interno de hardware, pool de licencas SaaS e combate a Shadow IT

CREATE TABLE internal_inventory (
    id BIGSERIAL PRIMARY KEY,
    catalog_item_id BIGINT NOT NULL REFERENCES catalog_items(id),
    capability_key VARCHAR(100) NOT NULL,
    inventory_type VARCHAR(30) NOT NULL CHECK (inventory_type IN ('HARDWARE_STOCK', 'SAAS_LICENSE_POOL')),
    available_quantity INTEGER NOT NULL CHECK (available_quantity >= 0),
    source_reference VARCHAR(120) NOT NULL,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT NOW(),
    CONSTRAINT uk_internal_inventory_item_type_ref UNIQUE (catalog_item_id, inventory_type, source_reference)
);

-- Seed de item Shadow IT (nao homologado) e alternativa homologada
INSERT INTO catalog_items (item_name, category, capability_key, billing_cycle, data_classification, sanctioned) VALUES
    ('trello gratuito', 'SAAS', 'project_management', 'MONTHLY', 'CONFIDENTIAL', FALSE),
    ('jira software', 'SAAS', 'project_management', 'MONTHLY', 'CONFIDENTIAL', TRUE)
ON CONFLICT DO NOTHING;

-- Seed de estoque interno (2 lotes que somados >= 3) e pool de licencas SaaS
INSERT INTO internal_inventory (catalog_item_id, capability_key, inventory_type, available_quantity, source_reference)
SELECT c.id, c.capability_key, inv.inventory_type, inv.available_quantity, inv.source_reference
FROM (VALUES
    ('cabo HDMI', 'HARDWARE_STOCK', 2, 'DEPOSITO-SP-A'),
    ('cabo HDMI', 'HARDWARE_STOCK', 2, 'DEPOSITO-RJ-B'),
    ('jira software', 'SAAS_LICENSE_POOL', 5, 'CONTRATO-ATLASSIAN-2026')
) AS inv(item_name, inventory_type, available_quantity, source_reference)
JOIN catalog_items c ON LOWER(TRIM(c.item_name)) = LOWER(TRIM(inv.item_name))
ON CONFLICT (catalog_item_id, inventory_type, source_reference) DO NOTHING;
