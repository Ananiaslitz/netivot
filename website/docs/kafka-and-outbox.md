---
title: Kafka Ingress & CloudEvents Outbox
sidebar_position: 10
---

# Kafka Ingress & CloudEvents 1.0 Outbox

Netivot runs with **PostgreSQL 16 alone** by default, and optionally integrates with **Apache Kafka** for event-driven saga triggers and CloudEvents 1.0 domain event publishing.

## Event Flow Architecture

```mermaid
flowchart LR
    KIn["Kafka Topics (netivot.workflow.start / resume)"] --> Worker["KafkaIngressWorker"]
    Worker --> UseCase["Start / Resume UseCases"]
    UseCase --> PG["PostgreSQL 16 (executions + outbox_messages)"]
    PG --> Outbox["OutboxPublisherWorker (SKIP LOCKED)"]
    Outbox --> KOut["KafkaOutboxDispatcher (netivot.saga.events)"]
    Outbox --> Hook["WebhookOutboxDispatcher (CloudEvents 1.0)"]
    Outbox -- "Max attempts exceeded" --> DLQ["DEAD_LETTER (Outbox DLQ)"]
```

## Kafka Ingress (`KafkaIngressWorker`)

- **Topics:** `netivot.workflow.start`, `netivot.workflow.resume` (configurable; supports KEDA lag-based autoscaling in `charts/netivot/values.yaml`).
- **Trace Propagation:** Extracts W3C `traceparent` and `x-trace-id` headers from Kafka records into OpenTelemetry / MDC.
- **Poison-Pill Handling:** Malformed payloads or unrecoverable errors are routed safely without blocking partition offsets.

## Transactional Outbox & DLQ Replay

1. Domain events (`WORKFLOW_STARTED`, `WORKFLOW_COMPLETED`, `COMPENSATED`, etc.) are inserted into `outbox_messages` **in the same PostgreSQL transaction** as the execution state update.
2. `OutboxPublisherWorker` claims pending messages with lease fencing tokens and exponential backoff (`next_retry_at` added in `V18`), publishing **CloudEvents 1.0** envelopes to Kafka and/or HTTP webhooks.
3. Messages exceeding max attempts transition to `DEAD_LETTER` and can be inspected and replayed by platform admins (`SEC_ADMIN` on tenant `default`):
   - `GET /v1/admin/outbox/dlq`
   - `POST /v1/admin/outbox/dlq/replay?id=<uuid>` (single) or `?limit=100` (batch)
