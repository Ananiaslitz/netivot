-- V14: Keyset pagination & trigram search indices, Outbox fencing tokens, and multi-tenant resume_idempotency

CREATE EXTENSION IF NOT EXISTS pg_trgm;

-- Trigram GIN indices for fast ILIKE / substring search in listExecutions
CREATE INDEX IF NOT EXISTS idx_workflow_executions_correlation_trgm
    ON workflow_executions USING GIN (correlation_id gin_trgm_ops);

CREATE INDEX IF NOT EXISTS idx_workflow_executions_idempotency_trgm
    ON workflow_executions USING GIN (idempotency_key gin_trgm_ops);

-- Keyset pagination composite index (tenant_id, created_at DESC, id DESC)
CREATE INDEX IF NOT EXISTS idx_workflow_executions_tenant_created_id_desc
    ON workflow_executions (tenant_id, created_at DESC, id DESC);

-- Outbox fencing token to prevent split-brain duplicate publish/fail transitions
ALTER TABLE workflow_outbox
    ADD COLUMN IF NOT EXISTS fencing_token UUID NULL;

CREATE INDEX IF NOT EXISTS idx_workflow_outbox_processing_fencing
    ON workflow_outbox (id, fencing_token)
    WHERE status = 'PROCESSING';

-- Multi-tenant isolation for resume_idempotency
ALTER TABLE resume_idempotency
    ADD COLUMN IF NOT EXISTS tenant_id VARCHAR(64) NOT NULL DEFAULT 'default';

ALTER TABLE resume_idempotency
    DROP CONSTRAINT IF EXISTS resume_idempotency_pkey;

ALTER TABLE resume_idempotency
    ADD CONSTRAINT resume_idempotency_pkey PRIMARY KEY (tenant_id, idempotency_key);
