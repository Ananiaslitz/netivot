-- Native PostgreSQL 16 RANGE partitioning for Admin Audit Log + BRIN time-series indices
CREATE TABLE IF NOT EXISTS admin_audit_log (
    id            UUID        NOT NULL,
    tenant_id     VARCHAR(64) NOT NULL DEFAULT 'default',
    actor         VARCHAR(255) NOT NULL,
    action        VARCHAR(128) NOT NULL,
    resource_type VARCHAR(64)  NOT NULL,
    resource_id   VARCHAR(255) NOT NULL,
    details       JSONB       NOT NULL DEFAULT '{}'::jsonb,
    created_at    TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    PRIMARY KEY (id, created_at)
) PARTITION BY RANGE (created_at);

CREATE TABLE IF NOT EXISTS admin_audit_log_default
    PARTITION OF admin_audit_log DEFAULT;

CREATE OR REPLACE FUNCTION ensure_monthly_audit_partition(target_ts TIMESTAMPTZ)
RETURNS VOID AS $$
DECLARE
    start_ts TIMESTAMPTZ := date_trunc('month', target_ts);
    end_ts   TIMESTAMPTZ := start_ts + INTERVAL '1 month';
    part_name TEXT := format('admin_audit_log_%s', to_char(start_ts, 'YYYY_MM'));
BEGIN
    EXECUTE format(
        'CREATE TABLE IF NOT EXISTS %I PARTITION OF admin_audit_log FOR VALUES FROM (%L) TO (%L)',
        part_name, start_ts, end_ts
    );
END;
$$ LANGUAGE plpgsql;

SELECT ensure_monthly_audit_partition(NOW());
SELECT ensure_monthly_audit_partition(NOW() + INTERVAL '1 month');

CREATE INDEX IF NOT EXISTS idx_admin_audit_log_tenant_created
    ON admin_audit_log (tenant_id, created_at DESC);

-- BRIN indices on append-only/time-ordered tables for low-overhead retention sweeps
CREATE INDEX IF NOT EXISTS idx_workflow_events_created_brin
    ON workflow_events USING BRIN (created_at);

CREATE INDEX IF NOT EXISTS idx_workflow_outbox_created_brin
    ON workflow_outbox USING BRIN (created_at);
