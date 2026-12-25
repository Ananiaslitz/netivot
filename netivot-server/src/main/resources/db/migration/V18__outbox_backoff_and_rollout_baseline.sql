-- V18: Outbox exponential backoff (next_retry_at) and explicit Canary baseline_version

ALTER TABLE workflow_outbox
    ADD COLUMN IF NOT EXISTS next_retry_at TIMESTAMPTZ NOT NULL DEFAULT NOW();

CREATE INDEX IF NOT EXISTS idx_workflow_outbox_pending_ready
    ON workflow_outbox (next_retry_at ASC, created_at ASC)
    WHERE status = 'PENDING';

ALTER TABLE workflow_rollouts
    ADD COLUMN IF NOT EXISTS baseline_version VARCHAR(64) NULL;
