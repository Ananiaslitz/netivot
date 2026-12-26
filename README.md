# Netivot — PostgreSQL-Native Declarative Saga Engine

A lightweight, CNCF-aligned **Saga Execution Coordinator (SEC)** built with **Kotlin 2.1+**, **Ktor 3.x**, **PostgreSQL 16**, and **CEL (Common Expression Language)**, following Clean Architecture and formal TLA+ verification.

> **Why Netivot?** Run durable workflows with **guaranteed LIFO compensation** using **only 1 JAR + PostgreSQL 16**—no external workflow cluster, Cassandra, or Elasticsearch required.

---

## Netivot vs. Temporal vs. Camunda 8

| Dimension | **Netivot** | **Temporal** | **Camunda 8 (Zeebe)** |
|---|---|---|---|
| **Authoring Model** | Declarative **YAML + CEL** state machines | *Code-first* durable execution SDKs | **BPMN 2.0** visual/XML models |
| **Minimum Infra** | **1 JVM service + PostgreSQL 16** | Temporal Cluster + DB + Elasticsearch | Zeebe Brokers + Operate + Tasklist + Elastic |
| **Compensation** | Native per-step `compensation:` (LIFO rollback) | Manual saga pattern in workflow code | BPMN compensation boundary events |
| **Best Fit** | Regulated/financial sagas needing zero-new-infra & fast onboarding | Long-running code workflows at massive scale | Enterprise BPMN process automation |

---

## 5-Minute Quickstart (Clone to Running Saga)

### 1. Start the Stack
```bash
docker compose up -d --build
```
Wait for `/health/ready`:
```bash
curl -sf http://localhost:8080/health/ready
```

### 2. Trigger & Resume a Saga
```bash
# Start pix-cashout (executes VALIDATE_ACCOUNT -> HOLD_FUNDS -> pauses at DISPATCH_SPI with 202 Accepted)
curl -s -X POST http://localhost:8080/v1/workflows/pix-cashout/executions \
  -H "Content-Type: application/json" \
  -H "Idempotency-Key: idem-demo-001" \
  -H "X-Correlation-Id: corr-demo-001" \
  -d '{"amount": 250.0, "pix_key": "user@example.com"}'

# Resume async callback (completes SETTLE_LEDGER -> COMPLETED_END)
curl -s -X POST http://localhost:8080/v1/workflows/resume/corr-demo-001 \
  -H "Content-Type: application/json" \
  -H "Idempotency-Key: idem-resume-001" \
  -d '{"event": "SPI_CONFIRMED", "data": {"end_to_end_id": "E2E-001"}}'
```

### 3. Inspect in the CNCF Admin Console & Grafana
- **Admin Console (Air-Gap Safe, Live DAG, Timeline, Signals, Time-Travel Reset):** http://localhost:8080/admin
- **Swagger UI (OpenAPI 3.1):** http://localhost:8080/docs
- **Grafana Dashboard:** http://localhost:3000/d/netivot-overview/netivot-saga-execution-coordinator
- **Prometheus UI:** http://localhost:9090

---

## Architecture & Module Maturity

```text
netivot/
├── netivot-contracts/   # [GA] Shared DTOs, ExecutionStatus, EventType
├── netivot-core/        # [GA] Pure Domain (SagaEngine, CompensationEngine, GraphValidator, CEL, UuidV7)
├── netivot-server/      # [GA] Ktor Netty Server, Postgres/Flyway, Workers, Security, REST & Admin UI
├── netivot-cli/         # [GA] Offline CLI (validate, mermaid, eval-cel)
├── netivot-sdk/         # [GA] Lightweight Kotlin Client SDK (NetivotClient)
├── charts/netivot/      # [GA] Kubernetes Helm Chart (see charts/netivot/README.md)
├── benchmarks/          # [GA] Reproducible k6 load test & PG sizing (see docs/benchmarks.md)
├── docs/formal/         # [GA] TLA+ formal specification (SagaCoordinator.tla)
├── observability/       # [GA] Prometheus config, Alert rules, and Grafana dashboard
└── sdks/                # [Experimental] Polyglot SDKs (Java 21, Go, TypeScript, PHP 8.2+)
```

*(Note: Core Saga orchestration, LIFO compensation, HTTP/Kafka ingress+outbox, and observability are GA; polyglot `sdks/`, Workflow Studio, and Feature Flags 2.0 are optional/experimental control-plane extensions.)*

---

## Key Environment Variables

| Variable | Default | Description |
|---|---|---|
| `DB_URL` / `DB_USER` / `DB_PASSWORD` | `localhost:5432/netivot` | PostgreSQL 16 JDBC connection |
| `DB_POOL_SIZE` | `16` | HikariCP max pool size (see [docs/benchmarks.md](./docs/benchmarks.md)) |
| `AUTH_ENABLED` | `false` | Enables JWT authentication & RBAC (`SEC_VIEWER`, `SEC_EXECUTOR`, `SEC_ADMIN`) |
| `TENANCY_MODE` | `STRICT` | `STRICT` (requires registered `ACTIVE` tenant) or `AUTO_PROVISION` |
| `OIDC_JWKS_URL` / `JWT_ISSUER` / `JWT_AUDIENCE` | — | Enables `RS256` OIDC verification via JWKS |
| `JWT_SECRET` | — | Required (>=32 chars) when `AUTH_ENABLED=true` without `OIDC_JWKS_URL` |
| `MASK_FIELDS` | — | Comma-separated fields masked in `workflow_events` (e.g. `cpf,pix_key`) |
| `ENCRYPTION_KEYS` / `ENCRYPTION_ACTIVE_KEY_ID` | — | Key Ring rotation map (`v1:<b64>,v2:<b64>`) for AES-256-GCM |
| `OTEL_EXPORTER_OTLP_ENDPOINT` | — | Enables OTLP gRPC span export |
| `START_OUTBOX_WORKER` / `OUTBOX_WEBHOOK_URL` | `false` / — | Enables CloudEvents 1.0 webhook publisher |
| `START_RETENTION_WORKER` / `RETENTION_DAYS` | `false` / `90` | Enables terminal execution cleanup |

---

## Load Benchmarks, Helm & Security

- **Load Benchmark & PostgreSQL Sizing Guide:** [docs/benchmarks.md](./docs/benchmarks.md)
- **Kubernetes Helm Chart:** [charts/netivot/README.md](./charts/netivot/README.md)
- **Zero-Downtime Key Ring Rotation:** Set `ENCRYPTION_KEYS="v1:<old_b64>,v2:<new_b64>"` and `ENCRYPTION_ACTIVE_KEY_ID="v2"`, roll out, and only retire `v1` after all `v1` executions pass retention.
- **Offline CLI & Full Test Suite:**
```bash
docker run --rm -v "${PWD}:/workspace" -w /workspace \
  -v /var/run/docker.sock:/var/run/docker.sock \
  -e TESTCONTAINERS_HOST_OVERRIDE=host.docker.internal \
  -e DOCKER_API_VERSION=1.44 \
  -e JAVA_TOOL_OPTIONS="-Dapi.version=1.44" \
  gradle:8.14-jdk21 gradle validateWorkflows test --no-daemon --project-cache-dir /tmp/gradle-project-cache
```

## Contributing & License

Licensed under [Apache License 2.0](./LICENSE). See [CONTRIBUTING.md](./CONTRIBUTING.md), [CODE_OF_CONDUCT.md](./CODE_OF_CONDUCT.md), and [SECURITY.md](./SECURITY.md).
