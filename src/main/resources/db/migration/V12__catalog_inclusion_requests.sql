-- PROCU-34 (RF-07): Structured catalog inclusion requests for uncataloged items

CREATE TABLE catalog_inclusion_requests (
    id BIGSERIAL PRIMARY KEY,
    item_name VARCHAR(200) NOT NULL,
    edition_or_version VARCHAR(120) NULL,
    estimated_quantity INTEGER NOT NULL CHECK (estimated_quantity > 0),
    justification TEXT NOT NULL,
    beneficiary_team VARCHAR(100) NULL,
    requester_sub VARCHAR(120) NOT NULL,
    department VARCHAR(50) NOT NULL,
    conversation_id UUID NULL REFERENCES agent_conversations(id) ON DELETE SET NULL,
    status VARCHAR(30) NOT NULL DEFAULT 'PENDING_TRIAGE'
        CHECK (status IN ('PENDING_TRIAGE', 'APPROVED', 'REJECTED')),
    triage_notes TEXT NULL,
    decided_by VARCHAR(120) NULL,
    decided_at TIMESTAMPTZ NULL,
    created_catalog_item_id BIGINT NULL REFERENCES catalog_items(id) ON DELETE SET NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_catalog_inclusion_requests_status_created
    ON catalog_inclusion_requests (status, created_at DESC, id DESC);

CREATE INDEX idx_catalog_inclusion_requests_requester
    ON catalog_inclusion_requests (LOWER(TRIM(requester_sub)), created_at DESC, id DESC);
