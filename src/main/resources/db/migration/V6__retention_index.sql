-- Phase 4: Terminal execution retention & archival index
CREATE INDEX IF NOT EXISTS idx_workflow_executions_retention
    ON workflow_executions (status, updated_at)
    WHERE status IN ('COMPLETED', 'FAILED', 'COMPENSATED', 'COMPENSATION_FAILED');
