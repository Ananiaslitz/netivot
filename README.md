# ktor-sec (Saga Execution Coordinator)

A high-concurrency, CNCF-aligned **Saga Execution Coordinator (SEC)** built with **Kotlin 2.1+**, **Ktor 3.x**, **PostgreSQL 16**, and **CEL (Common Expression Language)**, following Clean Architecture and Domain-Driven Design (DDD).

## Tech Stack

- **Language / Runtime**: Kotlin 2.1.x (JVM 21)
- **Web & HTTP Client**: Ktor 3.x (Netty server engine, CIO client engine)
- **Serialization**: `kotlinx.serialization` (JSON) + `charleskorn/kaml` (YAML without reflection)
- **Expression Engine**: `dev.cel:cel` (Common Expression Language with lazy Map adapter)
- **Database**: PostgreSQL 16 + HikariCP + Flyway (`V1`–`V11`) + JDBC (`JSONB` + `FOR UPDATE SKIP LOCKED`)
- **Observability**: Micrometer + Prometheus (`/metrics`), Grafana auto-provisioned dashboards, OpenTelemetry OTLP + W3C `traceparent`, CloudEvents 1.0 Outbox
- **Security & Control Plane**: Multi-tenancy Registry (`X-Tenant-Id`, `STRICT`/`AUTO_PROVISION`), Deterministic Feature Flags 2.0 (A/B/n + CEL rules) & Canary Rollouts, JWT `HS256` & OIDC `RS256` JWKS + RBAC, LGPD field masking & AES-256-GCM Key Ring rotation
- **License**: [Apache License 2.0](./LICENSE)

## Multi-Module Architecture

```text
ktor-sec/
├── ktor-sec-contracts/   # Shared DTOs, ExecutionStatus, EventType
├── ktor-sec-sdk/         # Lightweight Kotlin Client SDK (KtorSecClient)
├── ktor-sec-core/        # Pure Domain (SagaEngine, CompensationEngine, GraphValidator, CEL, UuidV7) & Use Cases
├── ktor-sec-cli/         # Offline CLI (validate, mermaid, eval-cel)
├── ktor-sec-server/      # Ktor Netty Server, Postgres/Flyway, Workers, Security, REST & CNCF Admin UI
├── sdks/                 # Official Polyglot SDKs (Java 21, Go, TypeScript, PHP 8.2+)
├── charts/ktor-sec/      # Official Kubernetes Helm Chart (HPA, PDB, ServiceAccount, ServiceMonitor)
├── observability/        # Prometheus config, Alert rules, and auto-provisioned Grafana dashboard
├── scripts/              # End-to-end live verification harness (verify-all-endpoints.ps1)
└── docs/formal/          # TLA+ formal specification (SagaCoordinator.tla)
```

## Quick Start (Docker Compose)

```bash
docker compose up -d --build
```

- **Swagger UI (OpenAPI 3.1):** http://localhost:8080/docs
- **Admin Console (Mermaid DAG & Event Trail):** http://localhost:8080/admin
- **Grafana Dashboard:** http://localhost:3000/d/ktor-sec-overview/ktor-sec-saga-execution-coordinator
- **Prometheus UI:** http://localhost:9090

## Kotlin Client SDK (`ktor-sec-sdk`)

```kotlin
val client = KtorSecClient(
    baseUrl = "http://localhost:8080",
    tenantId = "bank-a",
    bearerToken = jwtToken
)

val started = client.startExecution(
    workflowName = "pix-cashout",
    payload = buildJsonObject { put("amount", JsonPrimitive(250.0)) }
)
```

## Key Environment Variables

| Variable | Default | Description |
|---|---|---|
| `DB_URL` / `DB_USER` / `DB_PASSWORD` | `localhost:5432/ktor_sec` | PostgreSQL 16 JDBC connection |
| `AUTH_ENABLED` | `false` | Enables JWT authentication & RBAC (`SEC_VIEWER`, `SEC_EXECUTOR`, `SEC_ADMIN`) |
| `TENANCY_MODE` | `STRICT` | `STRICT` (requires registered `ACTIVE` tenant) or `AUTO_PROVISION` |
| `OIDC_JWKS_URL` / `JWT_ISSUER` / `JWT_AUDIENCE` | — | Enables `RS256` OIDC verification via JWKS |
| `JWT_SECRET` | — | Required (>=32 chars) when `AUTH_ENABLED=true` without `OIDC_JWKS_URL` |
| `MASK_FIELDS` | — | Comma-separated fields masked in `workflow_events` (e.g. `cpf,pix_key`) |
| `ENCRYPTION_KEYS` / `ENCRYPTION_ACTIVE_KEY_ID` | — | Key Ring rotation map (`v1:<b64>,v2:<b64>`) for AES-256-GCM |
| `OTEL_EXPORTER_OTLP_ENDPOINT` | — | Enables OTLP gRPC span export |
| `START_OUTBOX_WORKER` / `OUTBOX_WEBHOOK_URL` | `false` / — | Enables CloudEvents 1.0 webhook publisher |
| `START_RETENTION_WORKER` / `RETENTION_DAYS` | `false` / `90` | Enables terminal execution cleanup |

## Key Ring Rotation Runbook (Zero-Downtime)

1. Generate a new 256-bit Base64 key (`v2`) while keeping `v1` in `ENCRYPTION_KEYS`:
   `ENCRYPTION_KEYS="v1:<old_b64>,v2:<new_b64>"` and `ENCRYPTION_ACTIVE_KEY_ID="v2"`.
2. Deploy rolling update: new writes use `v2:...`, while existing `v1:...` rows continue decrypting seamlessly.
3. Only remove `v1` after all `v1` executions reach terminal status and pass retention.

## Running Tests & Offline CLI

```bash
docker run --rm -v "${PWD}:/workspace" -w /workspace \
  -v /var/run/docker.sock:/var/run/docker.sock \
  -e TESTCONTAINERS_HOST_OVERRIDE=host.docker.internal \
  -e DOCKER_API_VERSION=1.44 \
  -e JAVA_TOOL_OPTIONS="-Dapi.version=1.44" \
  gradle:8.14-jdk21 gradle validateWorkflows test --no-daemon --project-cache-dir /tmp/gradle-project-cache
```

## Contributing & Security

See [CONTRIBUTING.md](./CONTRIBUTING.md), [CODE_OF_CONDUCT.md](./CODE_OF_CONDUCT.md), and [SECURITY.md](./SECURITY.md).
