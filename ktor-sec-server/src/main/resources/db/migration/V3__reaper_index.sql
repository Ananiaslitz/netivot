-- P1/P2: Partial index for Reaper crash recovery of stuck RUNNING / COMPENSATING executions
CREATE INDEX IF NOT EXISTS idx_workflow_executions_stuck
    ON workflow_executions (updated_at)
    WHERE status IN ('RUNNING', 'COMPENSATING');
