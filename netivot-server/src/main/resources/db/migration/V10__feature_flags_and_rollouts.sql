-- Workflow-Native Feature Flags 2.0 & Canary Version Rollouts

CREATE TABLE IF NOT EXISTS feature_flags (
    flag_key VARCHAR(128) NOT NULL,
    tenant_id VARCHAR(64) NOT NULL DEFAULT '*',
    enabled BOOLEAN NOT NULL DEFAULT FALSE,
    value_json JSONB NOT NULL DEFAULT 'true'::jsonb,
    description TEXT NOT NULL DEFAULT '',
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    PRIMARY KEY (flag_key, tenant_id)
);

CREATE INDEX IF NOT EXISTS idx_feature_flags_tenant ON feature_flags (tenant_id);

CREATE TABLE IF NOT EXISTS workflow_rollouts (
    workflow_name VARCHAR(128) NOT NULL,
    tenant_id VARCHAR(64) NOT NULL DEFAULT '*',
    target_version VARCHAR(32) NOT NULL,
    percentage INT NOT NULL DEFAULT 0 CHECK (percentage >= 0 AND percentage <= 100),
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    PRIMARY KEY (workflow_name, tenant_id)
);

CREATE INDEX IF NOT EXISTS idx_workflow_rollouts_wf ON workflow_rollouts (workflow_name);
