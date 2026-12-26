# Netivot Load Benchmark & PostgreSQL Sizing Guide

Netivot uses PostgreSQL 16 (`FOR UPDATE SKIP LOCKED` + `JSONB` + Flyway) as both its durable event store and task/timeout coordinator—requiring **zero external brokers** (no Kafka, Cassandra, or Elasticsearch required to start). This guide provides a reproducible benchmark harness and production sizing formulas.

---

## 1. Reproducible k6 Benchmark Harness

### Prerequisites
- Docker & Docker Compose
- [Grafana k6](https://k6.io/docs/get-started/installation/)

### Run Against Local Stack
```bash
# 1. Start Netivot + Postgres 16 + WireMock + Prometheus + Grafana
docker compose up -d --build

# 2. Wait for readiness
curl -sf http://localhost:8080/health/ready

# 3. Run the Saga Start -> Async Resume -> Query load test
k6 run benchmarks/k6-saga-load.js
```

### Customizing Load Parameters
```bash
BASE_URL=http://localhost:8080 TENANT_ID=default k6 run --vus 50 --duration 60s benchmarks/k6-saga-load.js
```

Inspect live throughput, step latency, and HikariCP saturation in Grafana at `http://localhost:3000/d/netivot-overview/netivot-saga-execution-coordinator` or via `/metrics` (`hikaricp_connections_active`, `hikaricp_connections_pending`).

---

## 2. PostgreSQL 16 Connection Pool & HPA Sizing

In Netivot, HTTP API requests and background workers (`TimeoutSchedulerWorker`, `ReaperWorker`, `OutboxPublisherWorker`, `RetentionWorker`) share the HikariCP pool (`DB_POOL_SIZE`).

### Connection Budget Formula
Always ensure your maximum HPA pod count never exceeds PostgreSQL `max_connections`:

```text
max_app_connections = autoscaling.maxReplicas × env.DB_POOL_SIZE
required_pg_max_connections = max_app_connections + 30 (admin, migrations, monitoring)
```

> **Important Helm Default Check (`charts/netivot/values.yaml`):**  
> Default `autoscaling.maxReplicas` is `10` and `DB_POOL_SIZE` is `16`, which can open up to **160 connections**. Ensure PostgreSQL `max_connections >= 200` (or place PgBouncer in front of PostgreSQL), or lower `DB_POOL_SIZE` to `8–10` per pod.

### Recommended Pod & Pool Profiles

| Profile | Replicas | `DB_POOL_SIZE` | `MAX_CONCURRENT_EXECUTIONS` | `TIMEOUT_POLL_INTERVAL_MS` | Target Workload |
|---|---:|---:|---:|---:|---|
| **Starter / Dev** | 1–2 | `10` | `16` | `1000` | Low/medium traffic, single-node PG |
| **Production Balanced** | 2–6 | `12` | `24` | `500` | Financial / Pix / order sagas |
| **High-Replica Burst** | 4–10 | `8` | `20` | `1000` | Multi-pod HPA with PgBouncer or PG `max_connections >= 200` |

### PostgreSQL Tuning Checklist
1. **Autovacuum**: `workflow_executions` and `outbox_messages` experience frequent updates. Keep `autovacuum_vacuum_scale_factor = 0.05` on high-churn tables to prevent `SKIP LOCKED` scan bloat.
2. **Retention Worker**: Enable `START_RETENTION_WORKER=true` (`RETENTION_DAYS=90`) so terminal executions do not grow indefinitely.
3. **Readiness Flap Prevention**: Monitor `hikaricp_connections_pending > 0`. If pending connections spike, reduce `MAX_CONCURRENT_EXECUTIONS` below `DB_POOL_SIZE * 2` or increase `DB_POOL_SIZE` within your PG `max_connections` budget.

---

## 3. When to Choose Netivot vs. Temporal vs. Camunda 8

| Criterion | **Netivot** | **Temporal** | **Camunda 8 (Zeebe)** |
|---|---|---|---|
| **Best Fit** | Declarative YAML + CEL Sagas with **LIFO compensation** & **1-DB Postgres simplicity** | Complex *code-first* durable execution & long-running workflows (days/months) | Enterprise BPMN 2.0 visual modeling & compliance workflows |
| **Minimum Infrastructure** | **1 JAR + PostgreSQL 16** | Temporal Cluster + Cassandra/PG + Elasticsearch | Zeebe Brokers + Operate + Tasklist + Elasticsearch |
| **Compensation Model** | Native declarative LIFO compensation (`compensation:` per step) | Manual saga pattern in workflow code | BPMN Compensation Boundary Events |
| **Ceiling** | Bounded by single-primary PostgreSQL write/lock throughput | Horizontally sharded history shards | Horizontally partitioned Raft brokers |
