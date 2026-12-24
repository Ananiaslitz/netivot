-- Sprint P1: Outbox partial indices for active queue & published purge, plus execution keyset index
DROP INDEX IF EXISTS idx_workflow_outbox_created_brin;

CREATE INDEX IF NOT EXISTS idx_workflow_outbox_active_created
    ON workflow_outbox (created_at ASC)
    WHERE status IN ('PENDING', 'PROCESSING');

CREATE INDEX IF NOT EXISTS idx_workflow_outbox_published_at
    ON workflow_outbox (published_at ASC)
    WHERE status = 'PUBLISHED';

CREATE INDEX IF NOT EXISTS idx_workflow_executions_created_id
    ON workflow_executions (created_at DESC, id DESC);
