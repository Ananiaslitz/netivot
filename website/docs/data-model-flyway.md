---
title: Data Model & Flyway Migrations
sidebar_position: 11
---

# Data Model & Flyway Migrations (`V1`–`V18`)

Netivot uses **PostgreSQL 16** with **Flyway** (`V1`–`V18`) and time-ordered **RFC 9562 UUIDv7** primary keys (`UuidV7`) for B-tree index locality.

## Entity-Relationship Overview

```mermaid
erDiagram
    TENANTS ||--o{ WORKFLOW_EXECUTIONS : scopes
    WORKFLOW_DEFINITIONS ||--o{ WORKFLOW_EXECUTIONS : instantiates
    WORKFLOW_EXECUTIONS ||--o{ WORKFLOW_EVENTS : appends
    WORKFLOW_EXECUTIONS ||--o{ OUTBOX_MESSAGES : emits
    WORKFLOW_EXECUTIONS ||--o{ TASK_QUEUE : enqueues
    WORKFLOW_EXECUTIONS ||--o{ WORKFLOW_SIGNALS : receives
    WORKFLOW_EXECUTIONS ||--o{ HUMAN_TASKS : awaits
    TENANTS ||--o{ FEATURE_FLAGS : configures
    TENANTS ||--o{ WORKFLOW_ROLLOUTS : targets
```

## Migration Highlights (`V1`–`V18`)

| Migration | Purpose |
|---|---|
| `V1`–`V3` | Core `workflow_definitions`, `workflow_executions`, `workflow_events`, optimistic locking (`version`), reaper index |
| `V4`–`V8` | Enterprise core, security/tenancy, retention index, tenant idempotency, outbox lease fencing |
| `V9`–`V11` | `tenants` registry, `feature_flags`, `workflow_rollouts`, deterministic A/B/n & CEL flag rules |
| `V12`–`V14` | Monthly-partitioned `audit_log`, outbox purge, keyset pagination & `pg_trgm` search indexes |
| `V15`–`V17` | `task_queue`, `workflow_signals`, `child_workflow` links, `human_tasks`, BRIN time-series indexes |
| `V18` | `outbox_messages.next_retry_at` backoff + `workflow_rollouts.baseline_version` |
