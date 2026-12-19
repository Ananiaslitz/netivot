CREATE TABLE IF NOT EXISTS workflow_definitions (
    id              UUID PRIMARY KEY,
    name            VARCHAR(128) NOT NULL,
    version         VARCHAR(64)  NOT NULL,
    checksum_sha256 VARCHAR(64)  NOT NULL,
    yaml_content    TEXT         NOT NULL,
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_workflow_definitions_name_version UNIQUE (name, version)
);

CREATE TABLE IF NOT EXISTS workflow_executions (
    id               UUID PRIMARY KEY,
    workflow_name    VARCHAR(128) NOT NULL,
    workflow_version VARCHAR(64)  NOT NULL,
    idempotency_key  VARCHAR(255) NOT NULL,
    correlation_id   VARCHAR(255) NOT NULL,
    current_state    VARCHAR(128) NOT NULL,
    status           VARCHAR(32)  NOT NULL,
    context_data     JSONB        NOT NULL DEFAULT '{}'::jsonb,
    timeout_at       TIMESTAMPTZ  NULL,
    trace_id         VARCHAR(128) NULL,
    created_at       TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at       TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_workflow_executions_idempotency_key UNIQUE (idempotency_key),
    CONSTRAINT uq_workflow_executions_correlation_id UNIQUE (correlation_id)
);

CREATE INDEX IF NOT EXISTS idx_workflow_executions_waiting_timeout
    ON workflow_executions (status, timeout_at)
    WHERE status = 'WAITING_ASYNC';

CREATE TABLE IF NOT EXISTS workflow_events (
    id           UUID PRIMARY KEY,
    execution_id UUID         NOT NULL REFERENCES workflow_executions (id) ON DELETE CASCADE,
    sequence_num INT          NOT NULL,
    state_name   VARCHAR(128) NOT NULL,
    event_type   VARCHAR(64)  NOT NULL,
    payload      JSONB        NOT NULL DEFAULT '{}'::jsonb,
    created_at   TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_workflow_events_exec_seq UNIQUE (execution_id, sequence_num)
);

CREATE INDEX IF NOT EXISTS idx_workflow_events_exec_type_seq
    ON workflow_events (execution_id, event_type, sequence_num DESC);
