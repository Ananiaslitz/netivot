---
title: Resilience, Timeouts & Recovery
sidebar_position: 9
---

# Resilience, Timeouts & Recovery

Netivot is engineered for zero silent failures across slow downstream services, pod crashes, and split-brain lease races.

## Outbound HTTP Resilience (`KtorActionDispatcher`)

Every outbound step and compensation HTTP call passes through:
1. **SSRF Guard:** Blocks loopback/link-local/private metadata targets unless explicitly permitted in test/local overrides.
2. **Resilience4j Per-Host Isolation:** Dedicated `CircuitBreaker` and `Bulkhead` per target host prevent one degraded downstream service from exhausting Ktor CIO threads for other workflows.
3. **Exponential Backoff & Jitter:** Transient `5xx`/network errors retry with deterministic step `Idempotency-Key` (`{executionId}:{stateName}:v{version}`) and `X-Fencing-Token`.

## Lease Heartbeat, Reaper & Timeout Workers

```mermaid
sequenceDiagram
    participant Engine as SagaEngine (Pod A)
    participant DB as PostgreSQL 16
    participant Reaper as ReaperWorker (Pod B)
    participant Comp as CompensationEngine

    Engine->>DB: Claim execution (version = N)
    loop Every leaseHeartbeatIntervalMs
        Engine->>DB: renewLease(id, version = N)
    end
    Note over Engine: Pod A crashes (lease expires)
    Reaper->>DB: SELECT ... FOR UPDATE SKIP LOCKED (stale updated_at)
    DB-->>Reaper: Execution reclaimed (version = N+1)
    Reaper->>Comp: Trigger LIFO compensation (X-Fencing-Token = N+1)
```

- **`TimeoutSchedulerWorker`**: Polls `WAITING_ASYNC` executions whose `timeout_at <= NOW()` using `FOR UPDATE SKIP LOCKED`, routing to `on_timeout` or triggering LIFO compensation.
- **`ReaperWorker`**: Detects `RUNNING` executions with stale `updated_at` beyond `REAPER_STALE_THRESHOLD_MS` and safely reclaims them via optimistic version increment (`X-Fencing-Token`).
- **Two-Strike Heartbeat Abort**: If `renewLease` returns `false` or fails twice consecutively during a long step, `SagaEngine` aborts with `OptimisticLockException` to prevent split-brain execution.

## Time-Travel Execution Reset

Operators with `SEC_ADMIN` can rewind an execution back to any prior `STEP_OK` sequence number via the Admin Console (`↺ Reset to #seq`) or REST:

```bash
POST /v1/admin/executions/{executionId}/reset
Content-Type: application/json

{ "target_sequence": 3 }
```

This records a `RESET_EXECUTION` entry in `audit_log` and resets the execution state/context to the chosen checkpoint.
