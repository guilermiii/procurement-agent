-- Wave 3: Indexes for LGPD expiration/purge, stable conversation pagination, and pending inclusion deduplication

CREATE INDEX idx_agent_conversations_expired_updated
    ON agent_conversations (updated_at, id)
    WHERE status = 'EXPIRED';

CREATE INDEX idx_agent_conversations_owner_updated_id
    ON agent_conversations (LOWER(TRIM(owner_sub)), updated_at DESC, id DESC);

CREATE UNIQUE INDEX uk_catalog_inclusion_pending_item
    ON catalog_inclusion_requests (LOWER(TRIM(item_name)))
    WHERE status = 'PENDING_TRIAGE';
