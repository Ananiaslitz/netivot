---
title: Benchmarks & PostgreSQL Sizing
sidebar_position: 7
---

# Load Benchmarks & PostgreSQL 16 Sizing

Netivot uses PostgreSQL 16 (`FOR UPDATE SKIP LOCKED` + `JSONB`) as both its durable event store and timeout/task coordinator.

## Running the Reproducible k6 Benchmark

```bash
# 1. Start the local stack
docker compose up -d --build
curl -sf http://localhost:8080/health/ready

# 2. Run the Saga Start -> Async Resume -> Query load test
k6 run benchmarks/k6-saga-load.js
```

Default thresholds in `benchmarks/k6-saga-load.js`:
- `http_req_failed`: `< 1%`
- `http_req_duration`: `p(95) < 250ms`, `p(99) < 600ms`

## Connection Pool & HPA Formula

```text
max_app_connections = autoscaling.maxReplicas * env.DB_POOL_SIZE
required_pg_max_connections = max_app_connections + 30
```

> **Default Helm Check:** With `autoscaling.maxReplicas=10` and `DB_POOL_SIZE=16`, pods can open up to **160 connections**. Ensure PostgreSQL `max_connections >= 200` (or place PgBouncer in front of PostgreSQL), or reduce `DB_POOL_SIZE` to `8-10`.

## Recommended Profiles

| Profile | Replicas | `DB_POOL_SIZE` | `MAX_CONCURRENT_EXECUTIONS` | `TIMEOUT_POLL_INTERVAL_MS` |
|---|---:|---:|---:|---:|
| **Starter / Dev** | 1–2 | `10` | `16` | `1000` |
| **Production Balanced** | 2–6 | `12` | `24` | `500` |
| **High-Replica Burst** | 4–10 | `8` | `20` | `1000` |

## PostgreSQL Tuning Checklist
- Keep `autovacuum_vacuum_scale_factor = 0.05` on `workflow_executions` and `outbox_messages`.
- Enable `START_RETENTION_WORKER=true` (`RETENTION_DAYS=90`) to bound table growth.
- Monitor `hikaricp_connections_pending` in Grafana/Prometheus (`/metrics`).
