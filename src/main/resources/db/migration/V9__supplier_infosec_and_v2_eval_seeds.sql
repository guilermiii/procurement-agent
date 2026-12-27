-- Slice 6: Gate de Seguranca da Informacao (InfoSec / SOC 2 / LGPD) e seeds V2

ALTER TABLE suppliers
    ADD COLUMN infosec_certified BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN infosec_expires_at DATE,
    ADD COLUMN dpa_signed BOOLEAN NOT NULL DEFAULT FALSE;

-- Certificar fornecedores existentes para nao quebrar cenarios legados
UPDATE suppliers
SET infosec_certified = TRUE,
    infosec_expires_at = DATE '2028-12-31',
    dpa_signed = TRUE
WHERE name IN ('TechCorp Brasil', 'InforExpress', 'MegaTI');

-- Novo fornecedor certificado e seed SaaS RESTRICTED_PII com 4 cotacoes ACTIVE
INSERT INTO suppliers (name, status, infosec_certified, infosec_expires_at, dpa_signed) VALUES
    ('CloudSecure Corp', 'ACTIVE', TRUE, DATE '2028-12-31', TRUE),
    ('CheapSaaS Uncert', 'ACTIVE', FALSE, NULL, FALSE)
ON CONFLICT (name) DO NOTHING;

INSERT INTO catalog_items (item_name, category, capability_key, billing_cycle, data_classification, sanctioned) VALUES
    ('crm corporativo', 'SAAS', 'crm', 'MONTHLY', 'RESTRICTED_PII', TRUE)
ON CONFLICT DO NOTHING;

INSERT INTO quotes (supplier_id, catalog_item_id, item_name, unit_price, delivery_days)
SELECT s.id, c.id, 'crm corporativo', q.unit_price, q.delivery_days
FROM (VALUES
    ('CheapSaaS Uncert', 80.00, 1),
    ('TechCorp Brasil', 120.00, 2),
    ('InforExpress', 130.00, 2),
    ('CloudSecure Corp', 150.00, 1)
) AS q(supplier_name, unit_price, delivery_days)
JOIN suppliers s ON s.name = q.supplier_name
JOIN catalog_items c ON LOWER(TRIM(c.item_name)) = 'crm corporativo'
ON CONFLICT (supplier_id, catalog_item_id) DO NOTHING;

-- Remover certificacao de TechCorp/InforExpress? Nao: manter legados saudaveis.
