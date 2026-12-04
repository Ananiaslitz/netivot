package com.sec.sdk.java;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Zero-dependency Java 21 Client SDK for ktor-sec using java.net.http.HttpClient.
 */
public class KtorSecJavaClient {
    private final String baseUrl;
    private final String tenantId;
    private final String bearerToken;
    private final Duration timeout;
    private final HttpClient httpClient;

    public KtorSecJavaClient(String baseUrl) {
        this(baseUrl, "default", null, Duration.ofSeconds(15), HttpClient.newHttpClient());
    }

    public KtorSecJavaClient(String baseUrl, String tenantId, String bearerToken) {
        this(baseUrl, tenantId, bearerToken, Duration.ofSeconds(15), HttpClient.newHttpClient());
    }

    public KtorSecJavaClient(
        String baseUrl,
        String tenantId,
        String bearerToken,
        Duration timeout,
        HttpClient httpClient
    ) {
        this.baseUrl = baseUrl.replaceAll("/+$", "");
        this.tenantId = (tenantId == null || tenantId.isBlank()) ? "default" : tenantId;
        this.bearerToken = bearerToken;
        this.timeout = timeout;
        this.httpClient = httpClient;
    }

    public String startExecution(String workflowName, String jsonPayload) {
        return startExecution(workflowName, jsonPayload, UUID.randomUUID().toString(), UUID.randomUUID().toString(), null);
    }

    public String startExecution(
        String workflowName,
        String jsonPayload,
        String idempotencyKey,
        String correlationId,
        String traceId
    ) {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Idempotency-Key", idempotencyKey != null ? idempotencyKey : UUID.randomUUID().toString());
        headers.put("X-Correlation-Id", correlationId != null ? correlationId : UUID.randomUUID().toString());
        headers.put("X-Tenant-Id", tenantId);
        if (traceId != null && !traceId.isBlank()) {
            headers.put("X-Trace-Id", traceId);
        }
        return send("POST", "/v1/workflows/" + encode(workflowName) + "/executions", jsonPayload, headers);
    }

    public String resumeExecution(String correlationId, String event, String jsonData) {
        String body = "{\"event\":" + quote(event) + ",\"data\":" + (jsonData == null || jsonData.isBlank() ? "{}" : jsonData) + "}";
        Map<String, String> headers = Map.of(
            "Idempotency-Key", UUID.randomUUID().toString(),
            "X-Tenant-Id", tenantId
        );
        return send("POST", "/v1/workflows/resume/" + encode(correlationId), body, headers);
    }

    public String getExecution(String executionId) {
        return send("GET", "/v1/executions/" + encode(executionId), null, Map.of("X-Tenant-Id", tenantId));
    }

    public String listWorkflows() {
        return send("GET", "/v1/workflows", null, Map.of());
    }

    public String listTenants() {
        return send("GET", "/v1/admin/tenants", null, Map.of());
    }

    public String createTenant(String id, String name) {
        String body = "{\"id\":" + quote(id) + ",\"name\":" + quote(name) + "}";
        return send("POST", "/v1/admin/tenants", body, Map.of());
    }

    public String updateTenantStatus(String tenantId, String status) {
        String body = "{\"status\":" + quote(status) + "}";
        return send("PATCH", "/v1/admin/tenants/" + encode(tenantId) + "/status", body, Map.of());
    }

    public String forceCompensate(String executionId, String reason) {
        String body = "{\"reason\":" + quote(reason) + "}";
        return send("POST", "/v1/admin/executions/" + encode(executionId) + "/compensate", body, Map.of());
    }

    public String retryExecution(String executionId) {
        return send("POST", "/v1/admin/executions/" + encode(executionId) + "/retry", "", Map.of());
    }

    private String send(String method, String path, String body, Map<String, String> extraHeaders) {
        HttpRequest.Builder builder = HttpRequest.newBuilder()
            .uri(URI.create(baseUrl + path))
            .timeout(timeout);

        if (body != null) {
            builder.header("Content-Type", "application/json");
            builder.method(method, HttpRequest.BodyPublishers.ofString(body));
        } else {
            builder.method(method, HttpRequest.BodyPublishers.noBody());
        }

        if (bearerToken != null && !bearerToken.isBlank()) {
            builder.header("Authorization", "Bearer " + bearerToken);
        }
        extraHeaders.forEach(builder::header);

        try {
            HttpResponse<String> response = httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw new KtorSecException(response.statusCode(), response.body());
            }
            return response.body();
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            throw new RuntimeException("ktor-sec HTTP request failed: " + e.getMessage(), e);
        }
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private static String quote(String s) {
        return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }
}
