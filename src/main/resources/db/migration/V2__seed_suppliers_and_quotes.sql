-- Seed de fornecedores e cotacoes para o MVP e golden dataset
INSERT INTO suppliers (name, status) VALUES
    ('TechCorp Brasil', 'ACTIVE'),
    ('InforExpress', 'ACTIVE'),
    ('MegaTI', 'ACTIVE'),
    ('FornecedorX', 'BLOCKED')
ON CONFLICT (name) DO NOTHING;

INSERT INTO quotes (supplier_id, item_name, unit_price, delivery_days)
SELECT s.id, q.item_name, q.unit_price, q.delivery_days
FROM (VALUES
    ('TechCorp Brasil', 'mouse sem fio', 150.00, 2),
    ('InforExpress', 'mouse sem fio', 165.00, 1),
    ('MegaTI', 'mouse sem fio', 180.00, 3),
    ('TechCorp Brasil', 'monitor 27 polegadas', 1800.00, 3),
    ('InforExpress', 'monitor 27 polegadas', 1950.00, 2),
    ('TechCorp Brasil', 'notebook', 6200.00, 5),
    ('FornecedorX', 'licenca de software', 400.00, 1),
    ('TechCorp Brasil', 'cabo HDMI', 35.00, 5),
    ('InforExpress', 'cabo HDMI', 49.00, 1)
) AS q(supplier_name, item_name, unit_price, delivery_days)
JOIN suppliers s ON s.name = q.supplier_name;
