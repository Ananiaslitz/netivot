---
title: Workflows, YAML & CEL
sidebar_position: 3
---

# Declarative Workflows (YAML + CEL)

Netivot state machines are defined declaratively in YAML (`netivot-server/src/main/resources/workflows/` or a GitOps directory) and validated at startup by `GraphValidator`.

## Supported State Types

| State Type | Purpose |
|---|---|
| `task` | Synchronous HTTP action with optional `compensation:` and Resilience4j CircuitBreaker/Bulkhead |
| `async_wait` | Dispatches an async step and parks in `WAITING_ASYNC` until `/v1/workflows/resume/{correlationId}` or timeout |
| `human_task` | Human-in-the-loop approval with `candidate_groups`, `sla_ms`, `on_sla_breach`, and `/v1/human-tasks` API |
| `timer` | Durable scheduled delay persisted in PostgreSQL |
| `parallel` | Concurrent branch execution with deterministic `JsonMerge` |
| `map` | Fan-out iteration over array payloads |
| `child_workflow` | Invokes and tracks a nested workflow execution |
| `task_queue` | Pull-based worker queue (`POST /v1/tasks/poll`, `heartbeat`, `complete`, `fail`) |
| `end` | Terminal state (`COMPLETED` or `FAILED`) |

## Example State Definition

```yaml
name: approval-demo
version: 1.0.0
initial_state: MANAGER_APPROVAL
states:
  MANAGER_APPROVAL:
    type: human_task
    human_task:
      title: "Approve Transfer"
      candidate_groups: ["finance"]
      sla_ms: 86400000
      on_sla_breach: COMPENSATE
    transitions:
      - condition: "payload.approved == true"
        target: SETTLE
      - target: COMPENSATE
  SETTLE:
    type: task
    action:
      url: "${LEDGER_BASE_URL}/ledger/settlements"
    compensation:
      url: "${LEDGER_BASE_URL}/ledger/settlements/reverse"
    transitions:
      - target: DONE
  DONE:
    type: end
    terminal_status: COMPLETED
```

## Static Validation (`GraphValidator`)

Before any workflow is registered, `GraphValidator` rejects:
- Unknown `initial_state` or transition targets
- Unreachable dead states or missing terminal `end` states
- Infinite synchronous `task` cycles
- Shadowed transitions after an unconditional catch-all
- Invalid Google CEL expressions
