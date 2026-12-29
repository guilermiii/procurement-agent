-- PROCU-37 (V3 RF-10A): Enable pgvector extension and nullable embedding columns on catalog_items.
-- Feature-flagged at application level (procurement.embeddings.enabled=false by default).

CREATE EXTENSION IF NOT EXISTS vector;

ALTER TABLE catalog_items
    ADD COLUMN embedding vector(1536) NULL,
    ADD COLUMN embedding_model VARCHAR(100) NULL,
    ADD COLUMN embedding_updated_at TIMESTAMPTZ NULL;

CREATE INDEX idx_catalog_items_embedding_hnsw
    ON catalog_items USING hnsw (embedding vector_cosine_ops)
    WHERE embedding IS NOT NULL;
