-- V16: Wave 3 Camunda-parity features (Human-in-the-Loop Tasks, SLAs, and High-Scale BRIN/Composite Indices)

CREATE TABLE IF NOT EXISTS workflow_human_tasks (
    id UUID PRIMARY KEY,
    tenant_id VARCHAR(64) NOT NULL DEFAULT 'default',
    execution_id UUID NOT NULL REFERENCES workflow_executions(id) ON DELETE CASCADE,
    state_name VARCHAR(128) NOT NULL,
    title VARCHAR(255) NOT NULL,
    assignee VARCHAR(128) NULL,
    candidate_groups JSONB NOT NULL DEFAULT '[]'::jsonb,
    form_schema JSONB NOT NULL DEFAULT '{}'::jsonb,
    form_data JSONB NOT NULL DEFAULT '{}'::jsonb,
    status VARCHAR(32) NOT NULL DEFAULT 'PENDING', -- PENDING, CLAIMED, COMPLETED, REJECTED, EXPIRED
    claimed_by VARCHAR(128) NULL,
    completed_by VARCHAR(128) NULL,
    sla_expires_at TIMESTAMPTZ NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_human_tasks_inbox
    ON workflow_human_tasks (tenant_id, status, sla_expires_at ASC)
    WHERE status IN ('PENDING', 'CLAIMED');

CREATE INDEX IF NOT EXISTS idx_human_tasks_execution
    ON workflow_human_tasks (execution_id);

-- High-throughput BRIN indices for time-range archival and retention scans without write amplification
CREATE INDEX IF NOT EXISTS idx_workflow_executions_created_brin
    ON workflow_executions USING BRIN (created_at);

CREATE INDEX IF NOT EXISTS idx_workflow_events_created_brin
    ON workflow_events USING BRIN (created_at);
