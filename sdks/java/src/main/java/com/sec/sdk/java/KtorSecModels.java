package com.sec.sdk.java;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;
import java.util.Map;

public final class KtorSecModels {
    private KtorSecModels() {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ExecutionSnapshot(
        @JsonProperty("execution_id") String executionId,
        @JsonProperty("workflow_name") String workflowName,
        @JsonProperty("workflow_version") String workflowVersion,
        @JsonProperty("idempotency_key") String idempotencyKey,
        @JsonProperty("correlation_id") String correlationId,
        @JsonProperty("current_state") String currentState,
        @JsonProperty("status") ExecutionStatus status,
        @JsonProperty("context_data") Map<String, Object> contextData,
        @JsonProperty("timeout_at") String timeoutAt,
        @JsonProperty("trace_id") String traceId,
        @JsonProperty("tenant_id") String tenantId,
        @JsonProperty("version") long version,
        @JsonProperty("created_at") String createdAt,
        @JsonProperty("updated_at") String updatedAt
    ) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ExecutionEvent(
        @JsonProperty("id") String id,
        @JsonProperty("sequence_num") int sequenceNum,
        @JsonProperty("state_name") String stateName,
        @JsonProperty("event_type") String eventType,
        @JsonProperty("payload") Map<String, Object> payload,
        @JsonProperty("created_at") String createdAt
    ) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ExecutionDetails(
        @JsonProperty("execution") ExecutionSnapshot execution,
        @JsonProperty("events") List<ExecutionEvent> events
    ) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record WorkflowSummary(
        @JsonProperty("name") String name,
        @JsonProperty("version") String version,
        @JsonProperty("initial_state") String initialState,
        @JsonProperty("checksum_sha256") String checksumSha256,
        @JsonProperty("states") List<Map<String, Object>> states
    ) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Tenant(
        @JsonProperty("id") String id,
        @JsonProperty("name") String name,
        @JsonProperty("status") TenantStatus status,
        @JsonProperty("metadata") Map<String, Object> metadata,
        @JsonProperty("created_at") String createdAt,
        @JsonProperty("updated_at") String updatedAt
    ) {}

    public record RetryPolicy(int maxAttempts, long baseDelayMs, long maxDelayMs) {
        public static final RetryPolicy NONE = new RetryPolicy(1, 0, 0);
        public static final RetryPolicy DEFAULT = new RetryPolicy(3, 100, 2_000);

        public RetryPolicy {
            if (maxAttempts < 1) throw new IllegalArgumentException("maxAttempts must be >= 1");
            if (baseDelayMs < 0) throw new IllegalArgumentException("baseDelayMs must be >= 0");
            if (maxDelayMs < baseDelayMs) throw new IllegalArgumentException("maxDelayMs must be >= baseDelayMs");
        }
    }
}
