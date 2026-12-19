-- Scope idempotency_key per tenant to prevent cross-tenant IDOR
ALTER TABLE workflow_executions
    DROP CONSTRAINT IF EXISTS uq_workflow_executions_idempotency_key;

ALTER TABLE workflow_executions
    ADD CONSTRAINT uq_workflow_executions_tenant_idempotency UNIQUE (tenant_id, idempotency_key);

-- Support recovery of outbox messages stuck in PROCESSING
CREATE INDEX IF NOT EXISTS idx_workflow_outbox_processing
    ON workflow_outbox (created_at)
    WHERE status = 'PROCESSING';
