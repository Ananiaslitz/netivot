-- Multi-tenancy registry & per-tenant correlation_id scoping

CREATE TABLE IF NOT EXISTS tenants (
    id VARCHAR(64) PRIMARY KEY,
    name VARCHAR(128) NOT NULL,
    status VARCHAR(32) NOT NULL DEFAULT 'ACTIVE',
    metadata JSONB NOT NULL DEFAULT '{}'::jsonb,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_tenants_status ON tenants (status);

-- Seed default tenant idempotently
INSERT INTO tenants (id, name, status)
VALUES ('default', 'Default Tenant', 'ACTIVE')
ON CONFLICT (id) DO NOTHING;

-- Backfill any pre-existing tenant_id values from workflow_executions before adding FK
INSERT INTO tenants (id, name, status)
SELECT DISTINCT tenant_id, tenant_id, 'ACTIVE'
FROM workflow_executions
WHERE tenant_id IS NOT NULL AND tenant_id <> ''
ON CONFLICT (id) DO NOTHING;

ALTER TABLE workflow_executions
    DROP CONSTRAINT IF EXISTS fk_workflow_executions_tenant;

ALTER TABLE workflow_executions
    ADD CONSTRAINT fk_workflow_executions_tenant
    FOREIGN KEY (tenant_id) REFERENCES tenants (id);

-- Scope correlation_id per tenant to prevent cross-tenant collisions & enumeration
ALTER TABLE workflow_executions
    DROP CONSTRAINT IF EXISTS uq_workflow_executions_correlation_id;

DROP INDEX IF EXISTS uq_workflow_executions_correlation_id;

ALTER TABLE workflow_executions
    ADD CONSTRAINT uq_workflow_executions_tenant_correlation
    UNIQUE (tenant_id, correlation_id);
