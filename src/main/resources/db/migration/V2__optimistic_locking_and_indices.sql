-- P0: Optimistic Locking & Resume Idempotency
ALTER TABLE workflow_executions
    ADD COLUMN IF NOT EXISTS version BIGINT NOT NULL DEFAULT 1;

CREATE TABLE IF NOT EXISTS resume_idempotency (
    idempotency_key VARCHAR(255) PRIMARY KEY,
    execution_id    UUID         NOT NULL REFERENCES workflow_executions (id) ON DELETE CASCADE,
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

-- P1: Remove redundant 'status' column from partial index and enable HOT-friendly fillfactor
DROP INDEX IF EXISTS idx_workflow_executions_waiting_timeout;

CREATE INDEX idx_workflow_executions_waiting_timeout
    ON workflow_executions (timeout_at)
    WHERE status = 'WAITING_ASYNC';

ALTER TABLE workflow_executions SET (fillfactor = 80);
