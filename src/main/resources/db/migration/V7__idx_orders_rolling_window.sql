-- Slice 4: Indice para janela movel de 24h anti-fracionamento (Anti-Split PO)

CREATE INDEX idx_po_requester_status_created
    ON purchase_orders (LOWER(TRIM(requester)), status, created_at);
