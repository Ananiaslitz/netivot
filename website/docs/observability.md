---
title: Observability & Telemetry
sidebar_position: 13
---

# Observability, Tracing & Alerting

Netivot is instrumented for CNCF observability stacks out of the box (`observability/`).

## Telemetry Pipeline

```mermaid
flowchart LR
    Netivot["netivot-server"] -- "GET /metrics" --> Prom["Prometheus (15s scrape)"]
    Prom --> Grafana["Grafana (Auto-provisioned Dashboard)"]
    Prom --> Alerts["PromQL Alert Rules"]
    Netivot -- "OTLP gRPC (:4317)" --> OTel["OpenTelemetry Collector"]
    Netivot -- "JSON + MDC (traceId, executionId)" --> Logs["Stdout Structured Logs"]
```

## Prometheus Metrics Catalog (`MicrometerSagaMetrics`)

| Metric | Labels | Description |
|---|---|---|
| `netivot_executions_started_total` | `workflow` | Total saga executions started |
| `netivot_executions_finished_total` | `workflow`, `status` | Terminal executions by status (`COMPLETED`, `COMPENSATED`, `FAILED`, `COMPENSATION_FAILED`) |
| `netivot_compensations_total` | `workflow`, `result` | Compensation outcomes |
| `netivot_step_duration_seconds` | `workflow`, `state` | Histogram/timer of per-step execution latency |
| `netivot_flag_evaluations_total` | `flag`, `variant`, `reason` | Deterministic feature flag evaluation counters |

Standard Ktor HTTP server metrics, HikariCP pool metrics (`hikaricp_connections_active`, `hikaricp_connections_pending`), Resilience4j CircuitBreaker metrics, and JVM metrics are also exposed at `/metrics`.

## Distributed Tracing & Structured Logging

- **W3C `traceparent` + OTLP gRPC:** `ApplicationCallPipeline.Monitoring` starts `SpanKind.SERVER` spans and `KtorActionDispatcher` / `KafkaOutboxDispatcher` propagate `traceparent` downstream. Set `OTEL_EXPORTER_OTLP_ENDPOINT` to export spans.
- **Structured JSON Logs:** `logback.xml` uses `LogstashEncoder` with `traceId` and `executionId` MDC fields for instant log-to-trace correlation.
