-- V17: Partial indices for Retention/Outbox/HumanTasks and domain CHECK constraints

-- RetentionWorker index for purging expired terminal executions
CREATE INDEX IF NOT EXISTS idx_workflow_executions_terminal_updated
    ON workflow_executions (updated_at ASC)
    WHERE status IN ('COMPLETED', 'FAILED', 'COMPENSATED', 'COMPENSATION_FAILED');

-- Outbox stale processing claim and published purge partial indices
CREATE INDEX IF NOT EXISTS idx_workflow_outbox_processing_claimed_at
    ON workflow_outbox (claimed_at ASC)
    WHERE status = 'PROCESSING';

CREATE INDEX IF NOT EXISTS idx_workflow_outbox_published_at
    ON workflow_outbox (published_at ASC)
    WHERE status = 'PUBLISHED';

-- Human tasks inbox index aligned with NULLS LAST ordering
CREATE INDEX IF NOT EXISTS idx_human_tasks_inbox_sla
    ON workflow_human_tasks (tenant_id, sla_expires_at ASC NULLS LAST, created_at ASC)
    WHERE status IN ('PENDING', 'CLAIMED');

-- State machine CHECK constraints for V15/V16 tables
DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'chk_task_queue_status') THEN
        ALTER TABLE workflow_task_queue
            ADD CONSTRAINT chk_task_queue_status
            CHECK (status IN ('PENDING', 'LEASED', 'COMPLETED', 'FAILED'));
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'chk_human_tasks_status') THEN
        ALTER TABLE workflow_human_tasks
            ADD CONSTRAINT chk_human_tasks_status
            CHECK (status IN ('PENDING', 'CLAIMED', 'COMPLETED', 'REJECTED', 'EXPIRED'));
    END IF;
END $$;
