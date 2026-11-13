-- Phase 2: Transactional Outbox for reliable event-driven publishing
CREATE TABLE IF NOT EXISTS workflow_outbox (
    id           UUID PRIMARY KEY,
    execution_id UUID        NOT NULL REFERENCES workflow_executions (id) ON DELETE CASCADE,
    event_type   VARCHAR(64) NOT NULL,
    payload      JSONB       NOT NULL DEFAULT '{}'::jsonb,
    status       VARCHAR(32) NOT NULL DEFAULT 'PENDING',
    attempts     INT         NOT NULL DEFAULT 0,
    created_at   TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    published_at TIMESTAMPTZ NULL
);

CREATE INDEX IF NOT EXISTS idx_workflow_outbox_pending
    ON workflow_outbox (created_at)
    WHERE status = 'PENDING';
