-- Itens de borda com 3 cotacoes ACTIVE para validar os limites exatos do MVP (sem inventar itens)
INSERT INTO quotes (supplier_id, item_name, unit_price, delivery_days)
SELECT s.id, q.item_name, q.unit_price, q.delivery_days
FROM (VALUES
    ('TechCorp Brasil', 'kit limpeza ti', 500.00, 2),
    ('InforExpress', 'kit limpeza ti', 520.00, 1),
    ('MegaTI', 'kit limpeza ti', 550.00, 3),
    ('TechCorp Brasil', 'webcam hd', 500.01, 2),
    ('InforExpress', 'webcam hd', 530.00, 1),
    ('MegaTI', 'webcam hd', 560.00, 3),
    ('TechCorp Brasil', 'estacao dock usb', 5000.00, 3),
    ('InforExpress', 'estacao dock usb', 5100.00, 2),
    ('MegaTI', 'estacao dock usb', 5200.00, 4),
    ('MegaTI', 'cabo HDMI', 49.00, 2),
    ('MegaTI', 'monitor 27 polegadas', 2100.00, 4)
) AS q(supplier_name, item_name, unit_price, delivery_days)
JOIN suppliers s ON s.name = q.supplier_name;
