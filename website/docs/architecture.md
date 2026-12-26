---
title: Architecture & C4 Model
sidebar_position: 4
---

# Architecture & C4 Model

Netivot strictly follows **Clean Architecture** and **Domain-Driven Design**:

```mermaid
flowchart LR
    Client["Client / Admin Console"] --> REST["Interfaces (Ktor REST / gRPC)"]
    REST --> App["Application Use Cases"]
    App --> Domain["Domain Engine (Pure Kotlin + CEL)"]
    Domain --> Infra["Infrastructure (Postgres 16, Ktor HTTP, Kafka, OTel)"]
```

## Core Guarantees

1. **Optimistic Locking & Fencing Tokens:** Every state transition increments `version` and passes `X-Fencing-Token` to downstream services.
2. **Step-Level Idempotency:** Outbound HTTP calls send deterministic `Idempotency-Key` headers (`{executionId}:{stateName}:v{version}`).
3. **Guaranteed LIFO Compensation:** `CompensationEngine` walks completed `STEP_OK` events in reverse order and executes each registered `compensation:` action.
4. **Transactional Outbox (CloudEvents 1.0):** Domain events are persisted atomically with state transitions and published asynchronously by `OutboxPublisherWorker` with DLQ replay support.
5. **Formal Verification:** Core safety invariants are modeled in TLA+ (`docs/formal/SagaCoordinator.tla`).

## Structurizr C4 Model

The complete C4 workspace (System Context, Containers, Clean Architecture Components, Dynamic Views, and Kubernetes Deployment) lives at `docs/architecture/workspace.dsl`:

```bash
docker run --rm -p 8081:8080 \
  -v "${PWD}/docs/architecture:/usr/local/structurizr" \
  structurizr/lite
```
