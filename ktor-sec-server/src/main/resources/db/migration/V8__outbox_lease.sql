-- Outbox lease timestamp for safe crash recovery of PROCESSING messages
ALTER TABLE workflow_outbox
    ADD COLUMN IF NOT EXISTS claimed_at TIMESTAMPTZ NULL;

DROP INDEX IF EXISTS idx_workflow_outbox_processing;

CREATE INDEX idx_workflow_outbox_processing
    ON workflow_outbox (claimed_at)
    WHERE status = 'PROCESSING';
