-- Phase 3: Logical Multi-Tenancy
ALTER TABLE workflow_executions
    ADD COLUMN IF NOT EXISTS tenant_id VARCHAR(64) NOT NULL DEFAULT 'default';

CREATE INDEX IF NOT EXISTS idx_workflow_executions_tenant_status
    ON workflow_executions (tenant_id, status, updated_at DESC);
