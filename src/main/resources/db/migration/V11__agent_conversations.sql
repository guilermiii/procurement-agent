CREATE TABLE agent_conversations (
    id UUID PRIMARY KEY,
    owner_sub VARCHAR(120) NOT NULL,
    department VARCHAR(50) NOT NULL,
    status VARCHAR(20) NOT NULL DEFAULT 'ACTIVE'
        CHECK (status IN ('ACTIVE', 'COMPLETED', 'EXPIRED')),
    expires_at TIMESTAMPTZ NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_agent_conversations_owner_updated
    ON agent_conversations (LOWER(TRIM(owner_sub)), updated_at DESC);

CREATE INDEX idx_agent_conversations_expiry
    ON agent_conversations (expires_at)
    WHERE status <> 'EXPIRED';

CREATE TABLE agent_messages (
    id BIGSERIAL PRIMARY KEY,
    conversation_id UUID NOT NULL REFERENCES agent_conversations(id) ON DELETE CASCADE,
    idempotency_key VARCHAR(100) NOT NULL,
    role VARCHAR(20) NOT NULL
        CHECK (role IN ('USER', 'ASSISTANT')),
    content TEXT NOT NULL,
    response_mode VARCHAR(20)
        CHECK (response_mode IS NULL OR response_mode IN ('QUERY', 'TRANSACTION', 'CLARIFICATION')),
    purchase_order_id BIGINT NULL REFERENCES purchase_orders(id) ON DELETE SET NULL,
    structured_payload JSONB NULL,
    prompt_tokens INTEGER NOT NULL DEFAULT 0,
    completion_tokens INTEGER NOT NULL DEFAULT 0,
    estimated_cost_usd NUMERIC(10, 6) NOT NULL DEFAULT 0,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT uk_agent_messages_idempotency_role UNIQUE (idempotency_key, role)
);

CREATE INDEX idx_agent_messages_conv_created
    ON agent_messages (conversation_id, created_at DESC, id DESC);

ALTER TABLE purchase_orders
    ADD COLUMN beneficiary_team VARCHAR(100) NULL;
