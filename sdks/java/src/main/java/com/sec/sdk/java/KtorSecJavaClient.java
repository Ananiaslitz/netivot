package com.sec.sdk.java;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sec.sdk.java.KtorSecModels.ExecutionDetails;
import com.sec.sdk.java.KtorSecModels.ExecutionSnapshot;
import com.sec.sdk.java.KtorSecModels.RetryPolicy;
import com.sec.sdk.java.KtorSecModels.Tenant;
import com.sec.sdk.java.KtorSecModels.WorkflowSummary;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Production-grade Java 21 Client SDK for ktor-sec.
 */
public class KtorSecJavaClient implements AutoCloseable {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final HttpClient SHARED_CLIENT = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(5))
        .build();

    private final String baseUrl;
    private final String tenantId;
    private final String bearerToken;
    private final Duration timeout;
    private final HttpClient httpClient;
    private final boolean ownsHttpClient;
    private final RetryPolicy retryPolicy;

    public KtorSecJavaClient(String baseUrl) {
        this(baseUrl, "default", null, Duration.ofSeconds(15), SHARED_CLIENT, false, RetryPolicy.NONE);
    }

    public KtorSecJavaClient(String baseUrl, String tenantId, String bearerToken) {
        this(baseUrl, tenantId, bearerToken, Duration.ofSeconds(15), SHARED_CLIENT, false, RetryPolicy.NONE);
    }

    public KtorSecJavaClient(
        String baseUrl,
        String tenantId,
        String bearerToken,
        Duration timeout,
        HttpClient httpClient,
        RetryPolicy retryPolicy
    ) {
        this(
            baseUrl,
            tenantId,
            bearerToken,
            timeout,
            httpClient != null ? httpClient : HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build(),
            httpClient == null,
            retryPolicy
        );
    }

    private KtorSecJavaClient(
        String baseUrl,
        String tenantId,
        String bearerToken,
        Duration timeout,
        HttpClient httpClient,
        boolean ownsHttpClient,
        RetryPolicy retryPolicy
    ) {
        this.baseUrl = requireNonBlank(baseUrl, "baseUrl").replaceAll("/+$", "");
        this.tenantId = (tenantId == null || tenantId.isBlank()) ? "default" : tenantId;
        this.bearerToken = bearerToken;
        this.timeout = Objects.requireNonNull(timeout, "timeout must not be null");
        this.httpClient = Objects.requireNonNull(httpClient, "httpClient must not be null");
        this.ownsHttpClient = ownsHttpClient;
        this.retryPolicy = Objects.requireNonNull(retryPolicy, "retryPolicy must not be null");
    }

    public ExecutionSnapshot startExecution(String workflowName, Map<String, Object> payload) {
        return startExecution(workflowName, payload, null, null, null, null, null);
    }

    public ExecutionSnapshot startExecution(
        String workflowName,
        Map<String, Object> payload,
        String idempotencyKey,
        String correlationId,
        String traceId,
        String traceparent,
        String tenantIdOverride
    ) {
        String safeWorkflow = encodePath(requireNonBlank(workflowName, "workflowName"));
        String resolvedIdem = nonBlankOrUuid(idempotencyKey);
        String resolvedCorr = nonBlankOrUuid(correlationId);
        String resolvedTenant = (tenantIdOverride != null && !tenantIdOverride.isBlank()) ? tenantIdOverride : this.tenantId;

        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Idempotency-Key", resolvedIdem);
        headers.put("X-Correlation-Id", resolvedCorr);
        headers.put("X-Tenant-Id", resolvedTenant);
        if (traceId != null && !traceId.isBlank()) headers.put("X-Trace-Id", traceId);
        if (traceparent != null && !traceparent.isBlank()) headers.put("traceparent", traceparent);

        return sendWithRetry("POST", "/v1/workflows/" + safeWorkflow + "/executions", payload, headers,
            new TypeReference<>() {});
    }

    public CompletableFuture<ExecutionSnapshot> startExecutionAsync(String workflowName, Map<String, Object> payload) {
        return CompletableFuture.supplyAsync(() -> startExecution(workflowName, payload));
    }

    public ExecutionSnapshot resumeExecution(String correlationId, String event, Map<String, Object> data) {
        return resumeExecution(correlationId, event, data, null, null, null, null);
    }

    public ExecutionSnapshot resumeExecution(
        String correlationId,
        String event,
        Map<String, Object> data,
        String idempotencyKey,
        String traceId,
        String traceparent,
        String tenantIdOverride
    ) {
        String safeCorr = encodePath(requireNonBlank(correlationId, "correlationId"));
        String safeEvent = requireNonBlank(event, "event");
        String resolvedIdem = nonBlankOrUuid(idempotencyKey);
        String resolvedTenant = (tenantIdOverride != null && !tenantIdOverride.isBlank()) ? tenantIdOverride : this.tenantId;

        Map<String, Object> body = Map.of("event", safeEvent, "data", data != null ? data : Map.of());
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Idempotency-Key", resolvedIdem);
        headers.put("X-Tenant-Id", resolvedTenant);
        if (traceId != null && !traceId.isBlank()) headers.put("X-Trace-Id", traceId);
        if (traceparent != null && !traceparent.isBlank()) headers.put("traceparent", traceparent);

        return sendWithRetry("POST", "/v1/workflows/resume/" + safeCorr, body, headers, new TypeReference<>() {});
    }

    public ExecutionDetails getExecution(String executionId) {
        return getExecution(executionId, null);
    }

    public ExecutionDetails getExecution(String executionId, String tenantIdOverride) {
        String safeId = encodePath(requireNonBlank(executionId, "executionId"));
        String resolvedTenant = (tenantIdOverride != null && !tenantIdOverride.isBlank()) ? tenantIdOverride : this.tenantId;
        return sendWithRetry("GET", "/v1/executions/" + safeId, null, Map.of("X-Tenant-Id", resolvedTenant),
            new TypeReference<>() {});
    }

    public ExecutionDetails waitForCompletion(String executionId, Duration maxWait) {
        long deadlineNanos = System.nanoTime() + maxWait.toNanos();
        long intervalMs = 100L;
        while (true) {
            ExecutionDetails details = getExecution(executionId);
            if (details.execution().status().isTerminal()) {
                return details;
            }
            long remainingMs = (deadlineNanos - System.nanoTime()) / 1_000_000L;
            if (remainingMs <= 0) {
                throw new KtorSecException(408, "POLL_TIMEOUT",
                    "Execution '" + executionId + "' did not complete within " + maxWait);
            }
            long jitter = ThreadLocalRandom.current().nextLong(Math.max(1L, intervalMs / 2));
            sleepMs(Math.min(remainingMs, intervalMs + jitter));
            intervalMs = Math.min(1_000L, intervalMs * 2);
        }
    }

    public List<WorkflowSummary> listWorkflows() {
        return sendWithRetry("GET", "/v1/workflows", null, Map.of(), new TypeReference<>() {});
    }

    public List<Tenant> listTenants() {
        return sendWithRetry("GET", "/v1/admin/tenants", null, Map.of(), new TypeReference<>() {});
    }

    public Tenant createTenant(String id, String name, Map<String, Object> metadata) {
        requireNonBlank(id, "id");
        requireNonBlank(name, "name");
        Map<String, Object> body = Map.of("id", id, "name", name, "metadata", metadata != null ? metadata : Map.of());
        return sendWithRetry("POST", "/v1/admin/tenants", body, Map.of(), new TypeReference<>() {});
    }

    public Tenant updateTenantStatus(String tenantId, TenantStatus status) {
        String safeTenant = encodePath(requireNonBlank(tenantId, "tenantId"));
        Objects.requireNonNull(status, "status must not be null");
        return sendWithRetry("PATCH", "/v1/admin/tenants/" + safeTenant + "/status",
            Map.of("status", status.name()), Map.of(), new TypeReference<>() {});
    }

    public ExecutionSnapshot forceCompensate(String executionId, String reason) {
        String safeId = encodePath(requireNonBlank(executionId, "executionId"));
        Map<String, String> headers = Map.of("Idempotency-Key", UUID.randomUUID().toString());
        return sendWithRetry("POST", "/v1/admin/executions/" + safeId + "/compensate",
            Map.of("reason", reason != null ? reason : "Manual compensation"), headers, new TypeReference<>() {});
    }

    public ExecutionSnapshot retryExecution(String executionId) {
        String safeId = encodePath(requireNonBlank(executionId, "executionId"));
        Map<String, String> headers = Map.of("Idempotency-Key", UUID.randomUUID().toString());
        return sendWithRetry("POST", "/v1/admin/executions/" + safeId + "/retry", null, headers, new TypeReference<>() {});
    }

    private <T> T sendWithRetry(
        String method,
        String path,
        Object body,
        Map<String, String> extraHeaders,
        TypeReference<T> typeRef
    ) {
        int attempt = 0;
        while (true) {
            attempt++;
            try {
                return sendOnce(method, path, body, extraHeaders, typeRef);
            } catch (KtorSecException ex) {
                if (attempt >= retryPolicy.maxAttempts() || !ex.isRetryable()) throw ex;
            } catch (TransientTransportException ex) {
                if (attempt >= retryPolicy.maxAttempts()) throw new KtorSecException(0, "NETWORK_ERROR", ex.getMessage());
            }
            long exp = Math.min(retryPolicy.maxDelayMs(), retryPolicy.baseDelayMs() << Math.min(attempt - 1, 10));
            long sleep = exp > 0 ? ThreadLocalRandom.current().nextLong(exp + 1) : 0L;
            if (sleep > 0) sleepMs(sleep);
        }
    }

    private <T> T sendOnce(
        String method,
        String path,
        Object body,
        Map<String, String> extraHeaders,
        TypeReference<T> typeRef
    ) {
        try {
            HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl + path))
                .timeout(timeout);

            if (body != null) {
                builder.header("Content-Type", "application/json");
                builder.method(method, HttpRequest.BodyPublishers.ofString(MAPPER.writeValueAsString(body)));
            } else {
                builder.method(method, HttpRequest.BodyPublishers.noBody());
            }

            if (bearerToken != null && !bearerToken.isBlank()) {
                builder.header("Authorization", "Bearer " + bearerToken);
            }
            extraHeaders.forEach(builder::header);

            HttpResponse<String> response = httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw parseApiException(response.statusCode(), response.body());
            }
            return MAPPER.readValue(response.body(), typeRef);
        } catch (KtorSecException ex) {
            throw ex;
        } catch (IOException ex) {
            throw new TransientTransportException(ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new KtorSecException(0, "INTERRUPTED", "HTTP request interrupted");
        }
    }

    private static KtorSecException parseApiException(int statusCode, String body) {
        String code = "HTTP_" + statusCode;
        String message = body != null ? body : "";
        try {
            JsonNode node = MAPPER.readTree(message);
            if (node != null && node.isObject()) {
                if (node.hasNonNull("error")) code = node.get("error").asText();
                if (node.hasNonNull("message")) message = node.get("message").asText();
            }
        } catch (Exception ignored) {
        }
        return new KtorSecException(statusCode, code, message);
    }

    private static String encodePath(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private static String requireNonBlank(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return value;
    }

    private static String nonBlankOrUuid(String value) {
        return (value != null && !value.isBlank()) ? value : UUID.randomUUID().toString();
    }

    private static void sleepMs(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new KtorSecException(0, "INTERRUPTED", "Retry sleep interrupted");
        }
    }

    @Override
    public void close() {
        if (ownsHttpClient) {
            httpClient.close();
        }
    }

    private static final class TransientTransportException extends RuntimeException {
        TransientTransportException(Throwable cause) { super(cause.getMessage(), cause); }
    }
}
