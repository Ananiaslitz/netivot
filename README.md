# ktor-sec (Saga Execution Coordinator)

A high-concurrency, declarative **Saga Execution Coordinator (SEC)** built with **Kotlin 2.0+**, **Ktor 3.x**, **PostgreSQL 16**, and **CEL (Common Expression Language)**, following Clean Architecture and Domain-Driven Design (DDD).

## Tech Stack

- **Language / Runtime**: Kotlin 2.1.x (JVM 21)
- **Web & HTTP Client**: Ktor 3.x (Netty server engine, CIO client engine)
- **Serialization**: `kotlinx.serialization` (JSON) + `charleskorn/kaml` (YAML without reflection)
- **Expression Engine**: `dev.cel:cel` (Common Expression Language)
- **Database**: PostgreSQL 16 + HikariCP + Flyway + JDBC (`JSONB` + `FOR UPDATE SKIP LOCKED`)
- **Observability**: Micrometer + Prometheus (`/metrics`), CallLogging, StatusPages, OpenTelemetry trace propagation
- **Testing**: JUnit 5, MockK, Ktor `testApplication`, Testcontainers (PostgreSQL), WireMock

## Architecture

```text
src/main/kotlin/com/sec/
├── domain/
│   ├── model/         # WorkflowDefinition, StateNode, Transition, Execution, ExecutionEvent, ExecutionStatus
│   ├── engine/        # SagaEngine, CompensationEngine, ConditionEvaluator (CEL), GraphValidator
│   └── port/          # ExecutionRepository, DefinitionRepository, ActionDispatcherPort
├── application/
│   └── usecase/       # StartWorkflowUseCase, ResumeAsyncWorkflowUseCase, ProcessTimeoutsUseCase
├── infrastructure/
│   ├── yaml/          # YamlWorkflowLoader (loads *.yml from workflows/)
│   ├── persistence/   # PostgresExecutionRepository, PostgresDefinitionRepository, FlywayConfig
│   ├── http/          # KtorActionDispatcher (Idempotency-Key & TraceId propagation)
│   └── worker/        # TimeoutSchedulerWorker (Coroutine loop with SKIP LOCKED)
└── interfaces/
    └── rest/          # WorkflowRoutes, ExecutionQueryRoutes, GlobalErrorHandling
```

## Getting Started

### Prerequisites

- Docker & Docker Compose
- (Optional for local builds without Docker) JDK 21 & Gradle 8.14+

### Running Infrastructure Locally

```bash
docker compose up -d postgres wiremock
```

### Running Tests (via Docker)

```bash
docker run --rm -v "${PWD}:/workspace" -w /workspace \
  -v /var/run/docker.sock:/var/run/docker.sock \
  gradle:8.14-jdk21 gradle test
```

## REST Endpoints & UI

- `GET /docs` — Interactive Swagger UI (OpenAPI 3.1 at `/openapi.yaml`)
- `GET /admin` — Embedded Admin Console (Mermaid DAG viewer, event timeline, Force Compensate & Retry)
- `POST /v1/workflows/{workflowName}/executions` — Start a saga (`Idempotency-Key` required, `X-Correlation-Id` & `X-Tenant-Id` optional)
- `POST /v1/workflows/resume/{correlationId}` — Resume an execution in `WAITING_ASYNC`
- `GET /v1/executions/{executionId}` — Get execution snapshot and ordered `workflow_events`
- `GET /v1/workflows` — List loaded workflows, versions, and states
- `GET /v1/admin/executions` / `POST /v1/admin/executions/{id}/compensate` / `POST /v1/admin/executions/{id}/retry`
- `GET /health` & `GET /metrics` — PostgreSQL-backed health check & Prometheus metrics

## Offline CLI & Schema

- `gradle validateWorkflows` — Validates all `workflows/*.yml` graphs and CEL rules offline
- `schemas/workflow-schema.json` — JSON Schema for IDE autocomplete and inline validation
- `observability/` — Ready-to-import Grafana dashboard and Prometheus alert rules
- `charts/ktor-sec/` — Official Kubernetes Helm Chart (HPA, PDB, startup/liveness/readiness probes)

## Commit Standards

This repository enforces **Atomic Commits** and the [Conventional Commits](https://www.conventionalcommits.org/) specification (in English).
