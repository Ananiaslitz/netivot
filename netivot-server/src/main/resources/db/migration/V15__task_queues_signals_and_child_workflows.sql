-- V15: Wave 2 Temporal-parity features (Pull-based Task Queues, Durable Signals, Child Workflows)

CREATE TABLE IF NOT EXISTS workflow_task_queue (
    id UUID PRIMARY KEY,
    tenant_id VARCHAR(64) NOT NULL DEFAULT 'default',
    queue_name VARCHAR(128) NOT NULL,
    execution_id UUID NOT NULL REFERENCES workflow_executions(id) ON DELETE CASCADE,
    state_name VARCHAR(128) NOT NULL,
    task_token UUID NOT NULL,
    payload JSONB NOT NULL DEFAULT '{}'::jsonb,
    status VARCHAR(32) NOT NULL DEFAULT 'PENDING',
    worker_id VARCHAR(128) NULL,
    lease_expires_at TIMESTAMPTZ NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_task_queue_poll
    ON workflow_task_queue (tenant_id, queue_name, status, created_at ASC)
    WHERE status = 'PENDING';

CREATE INDEX IF NOT EXISTS idx_task_queue_lease
    ON workflow_task_queue (status, lease_expires_at)
    WHERE status = 'LEASED';

CREATE TABLE IF NOT EXISTS workflow_signals (
    id UUID PRIMARY KEY,
    tenant_id VARCHAR(64) NOT NULL DEFAULT 'default',
    correlation_id VARCHAR(255) NOT NULL,
    signal_name VARCHAR(128) NOT NULL,
    payload JSONB NOT NULL DEFAULT '{}'::jsonb,
    consumed_at TIMESTAMPTZ NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_workflow_signals_unconsumed
    ON workflow_signals (tenant_id, correlation_id, signal_name, created_at ASC)
    WHERE consumed_at IS NULL;

ALTER TABLE workflow_executions
    ADD COLUMN IF NOT EXISTS parent_execution_id UUID NULL REFERENCES workflow_executions(id) ON DELETE SET NULL,
    ADD COLUMN IF NOT EXISTS parent_state_name VARCHAR(128) NULL;

CREATE INDEX IF NOT EXISTS idx_workflow_executions_parent
    ON workflow_executions (parent_execution_id)
    WHERE parent_execution_id IS NOT NULL;
