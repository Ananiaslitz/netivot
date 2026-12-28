---
title: Architecture & C4 Model
sidebar_position: 4
---

# Architecture & C4 Model

Netivot strictly follows **Clean Architecture** and **Domain-Driven Design** (`domain` -> `application` -> `infrastructure` / `interfaces`). All diagrams below are exported directly from the canonical Structurizr DSL (`docs/architecture/workspace.dsl`).

## Core Guarantees

1. **Optimistic Locking & Fencing Tokens:** Every state transition increments `version` and passes `X-Fencing-Token` to downstream services.
2. **Step-Level Idempotency:** Outbound HTTP calls send deterministic `Idempotency-Key` headers (`{executionId}:{stateName}:v{version}`).
3. **Guaranteed LIFO Compensation:** `CompensationEngine` walks completed `STEP_OK` events in reverse order and executes each registered `compensation:` action.
4. **Transactional Outbox (CloudEvents 1.0):** Domain events are persisted atomically with state transitions and published asynchronously by `OutboxPublisherWorker` with DLQ replay support.
5. **Formal Verification:** Core safety invariants are modeled in TLA+ (`docs/formal/SagaCoordinator.tla`).

---
## C4 Level 1 — System Context

```mermaid
graph LR
  linkStyle default fill:#0c1220,color:#e2e8f0

  subgraph diagram ["System Context View: Netivot"]
    style diagram fill:transparent,stroke:transparent

    1["Platform Engineer / SRE
[Person]
Authors YAML + CEL workflows, monitors sagas, manages tenants/flags, and triggers DLQ replays or time-travel resets."]
    style 1 fill:#1e293b,stroke:#38bdf8,color:#f8fafc
    2["Client Microservices
[Software System]
Triggers workflows, polls execution status, and delivers async resume callbacks or task/signal completions."]
    style 2 fill:#1e293b,stroke:#64748b,color:#e2e8f0
    3["Downstream HTTP Services
[Software System]
External domain microservices (e.g., Ledger, SPI, Pix Core) and webhook endpoints invoked by saga steps and compensations."]
    style 3 fill:#1e293b,stroke:#64748b,color:#e2e8f0
    4["Apache Kafka
[Software System]
Optional event streaming backbone for asynchronous workflow ingress (start/resume) and CloudEvents outbox publishing."]
    style 4 fill:#1e293b,stroke:#64748b,color:#e2e8f0
    5["OIDC / JWKS Identity Provider
[Software System]
External identity provider issuing RS256 JWTs and serving JWKS public keys for RBAC (SEC_VIEWER, SEC_EXECUTOR, SEC_ADMIN)."]
    style 5 fill:#1e293b,stroke:#64748b,color:#e2e8f0
    6["Observability Stack
[Software System]
Prometheus (scraping /metrics), Grafana dashboards, and OpenTelemetry Collector (OTLP gRPC traces)."]
    style 6 fill:#1e293b,stroke:#64748b,color:#e2e8f0
    7["OPA Policy Engine
[Software System]
Optional Open Policy Agent evaluating fine-grained RBAC/ABAC policies for sensitive Admin operations."]
    style 7 fill:#1e293b,stroke:#64748b,color:#e2e8f0
    8["Netivot
[Software System]
PostgreSQL-native declarative Saga Execution Coordinator (SEC) driven by YAML + CEL state machines with guaranteed LIFO compensation."]
    style 8 fill:#0f172a,stroke:#38bdf8,color:#f8fafc

    1-. "Monitors sagas, manages tenants/flags, validates YAML, and triggers resets/replays
[HTTPS / CLI]" .->8
    2-. "Starts and resumes sagas, polls status, completes tasks/signals
[REST / gRPC / SDK]" .->8
    8-. "Executes forward HTTP steps, LIFO compensations, and webhook outbox events
[HTTPS / JSON]" .->3
    8-. "Consumes start/resume commands and publishes CloudEvents 1.0 outbox messages
[Kafka Protocol]" .->4
    8-. "Fetches JWKS public keys to verify RS256 JWT tokens
[HTTPS / JWKS]" .->5
    6-. "Scrapes Prometheus metrics from /metrics
[HTTP]" .->8
    8-. "Exports distributed traces via OTLP gRPC
[OTLP gRPC]" .->6
    8-. "Evaluates RBAC/ABAC policies for Admin operations
[HTTP / JSON]" .->7

  end
```

## C4 Level 2 — Containers

```mermaid
graph LR
  linkStyle default fill:#0c1220,color:#e2e8f0

  subgraph diagram ["Container View: Netivot"]
    style diagram fill:transparent,stroke:transparent

    1["Platform Engineer / SRE
[Person]
Authors YAML + CEL workflows, monitors sagas, manages tenants/flags, and triggers DLQ replays or time-travel resets."]
    style 1 fill:#1e293b,stroke:#38bdf8,color:#f8fafc
    2["Client Microservices
[Software System]
Triggers workflows, polls execution status, and delivers async resume callbacks or task/signal completions."]
    style 2 fill:#1e293b,stroke:#64748b,color:#e2e8f0
    3["Downstream HTTP Services
[Software System]
External domain microservices (e.g., Ledger, SPI, Pix Core) and webhook endpoints invoked by saga steps and compensations."]
    style 3 fill:#1e293b,stroke:#64748b,color:#e2e8f0
    4["Apache Kafka
[Software System]
Optional event streaming backbone for asynchronous workflow ingress (start/resume) and CloudEvents outbox publishing."]
    style 4 fill:#1e293b,stroke:#64748b,color:#e2e8f0
    5["OIDC / JWKS Identity Provider
[Software System]
External identity provider issuing RS256 JWTs and serving JWKS public keys for RBAC (SEC_VIEWER, SEC_EXECUTOR, SEC_ADMIN)."]
    style 5 fill:#1e293b,stroke:#64748b,color:#e2e8f0
    6["Observability Stack
[Software System]
Prometheus (scraping /metrics), Grafana dashboards, and OpenTelemetry Collector (OTLP gRPC traces)."]
    style 6 fill:#1e293b,stroke:#64748b,color:#e2e8f0
    7["OPA Policy Engine
[Software System]
Optional Open Policy Agent evaluating fine-grained RBAC/ABAC policies for sensitive Admin operations."]
    style 7 fill:#1e293b,stroke:#64748b,color:#e2e8f0

    subgraph 8 ["Netivot"]
      style 8 fill:#0c1220,stroke:#38bdf8,color:#38bdf8

      45["CNCF Admin Console
[Container: HTML, Tailwind CSS, Mermaid.js]
Air-gap safe single-page application served at /admin with live Mermaid DAGs, execution timelines, signals, and time-travel reset."]
      style 45 fill:#1e293b,stroke:#818cf8,color:#f8fafc
      46["Background Workers
[Container: Kotlin Coroutines, Kafka Client]
In-process coroutine workers: TimeoutSchedulerWorker, ReaperWorker, OutboxPublisherWorker, RetentionWorker, and KafkaIngressWorker."]
      style 46 fill:#1e293b,stroke:#f59e0b,color:#f8fafc
      47[("PostgreSQL 16
[Container: PostgreSQL 16]
Relational store with Flyway migrations (V1-V18) for executions, workflow_events, outbox, task_queue, signals, human_tasks, tenants, feature_flags, and partitioned audit_log.")]
      style 47 fill:#0f172a,stroke:#10b981,color:#f8fafc
      48("netivot-cli
[Container: Kotlin CLI]
Offline CLI for validating YAML workflows, rendering Mermaid DAGs, and evaluating CEL expressions.")
      style 48 fill:#334155,stroke:#94a3b8,color:#f8fafc
      49["netivot-sdk & Polyglot SDKs
[Container: Kotlin, Java, Go, TS, PHP]
Client libraries for Kotlin, Java 21, Go, TypeScript, and PHP 8.2+ with automatic Idempotency-Key and retry/backoff."]
      style 49 fill:#1e293b,stroke:#38bdf8,color:#f8fafc
      9("netivot-server
[Container: Kotlin 2.1, Ktor 3 (Netty), gRPC]
Clean Architecture saga coordinator exposing REST (OpenAPI 3.1), gRPC, /health/*, and /metrics endpoints.")
      style 9 fill:#0f172a,stroke:#38bdf8,color:#f8fafc
    end

    1-. "Inspects DAGs, timelines, DLQ, and triggers resets
[HTTPS (/admin)]" .->45
    1-. "Validates YAML workflows, renders Mermaid, evaluates CEL offline
[CLI]" .->48
    2-. "Uses typed client API with retries and idempotency
[In-process]" .->49
    2-. "Calls REST (/v1/*) or gRPC APIs directly
[HTTPS / gRPC]" .->9
    49-. "Invokes saga start, resume, query, and tenant endpoints
[HTTPS / JSON]" .->9
    45-. "Calls Admin, Studio, ExecutionQuery, Tenant, and Flag APIs
[HTTPS / JSON]" .->9
    9-. "Reads/writes executions, events, outbox, definitions, tenants, flags, tasks, signals
[JDBC / PostgreSQL]" .->47
    9-. "Dispatches HTTP step actions and LIFO compensations
[HTTPS / JSON]" .->3
    9-. "Fetches JWKS keys for JWT verification
[HTTPS / JWKS]" .->5
    9-. "Evaluates Admin authorization policies
[HTTP / JSON]" .->7
    9-. "Exports OTLP traces
[OTLP gRPC]" .->6
    6-. "Scrapes /metrics
[HTTP]" .->9
    46-. "Invokes ProcessTimeouts, ProcessStuckExecutions, StartWorkflow, and ResumeAsyncWorkflow use cases
[In-process]" .->9
    46-. "Claims timeouts, stale leases, outbox messages, and purges retention data
[JDBC / PostgreSQL]" .->47
    46-. "Consumes netivot.workflow.start/resume and publishes to netivot.saga.events
[Kafka Protocol]" .->4
    46-. "Delivers CloudEvents 1.0 webhook outbox notifications
[HTTPS / JSON]" .->3

  end
```

## C4 Level 3 — Components (
etivot-server)

```mermaid
graph LR
  linkStyle default fill:#0c1220,color:#e2e8f0

  subgraph diagram ["Component View: Netivot - netivot-server"]
    style diagram fill:transparent,stroke:transparent

    1["Platform Engineer / SRE
[Person]
Authors YAML + CEL workflows, monitors sagas, manages tenants/flags, and triggers DLQ replays or time-travel resets."]
    style 1 fill:#1e293b,stroke:#38bdf8,color:#f8fafc

    2["Client Microservices
[Software System]
Triggers workflows, polls execution status, and delivers async resume callbacks or task/signal completions."]
    style 2 fill:#1e293b,stroke:#64748b,color:#e2e8f0
    3["Downstream HTTP Services
[Software System]
External domain microservices (e.g., Ledger, SPI, Pix Core) and webhook endpoints invoked by saga steps and compensations."]
    style 3 fill:#1e293b,stroke:#64748b,color:#e2e8f0
    5["OIDC / JWKS Identity Provider
[Software System]
External identity provider issuing RS256 JWTs and serving JWKS public keys for RBAC (SEC_VIEWER, SEC_EXECUTOR, SEC_ADMIN)."]
    style 5 fill:#1e293b,stroke:#64748b,color:#e2e8f0
    6["Observability Stack
[Software System]
Prometheus (scraping /metrics), Grafana dashboards, and OpenTelemetry Collector (OTLP gRPC traces)."]
    style 6 fill:#1e293b,stroke:#64748b,color:#e2e8f0
    7["OPA Policy Engine
[Software System]
Optional Open Policy Agent evaluating fine-grained RBAC/ABAC policies for sensitive Admin operations."]
    style 7 fill:#1e293b,stroke:#64748b,color:#e2e8f0

    subgraph 8 ["Netivot"]
      style 8 fill:#0c1220,stroke:#38bdf8,color:#38bdf8

      subgraph 9 ["netivot-server"]
        style 9 fill:#0c1220,stroke:#38bdf8,color:#38bdf8

        subgraph group1 ["Application"]
          style group1 fill:#0c1220,stroke:#cccccc,color:#cccccc,stroke-dasharray:5

          19("StartWorkflowUseCase
[Component: Kotlin UseCase]
Validates tenant/flags, enforces idempotency, acquires concurrency semaphore, and starts execution via SagaEngine.")
          style 19 fill:#312e81,stroke:#818cf8,color:#f8fafc
          20("ResumeAsyncWorkflowUseCase
[Component: Kotlin UseCase]
Resolves execution by correlationId, applies optimistic locking, and resumes suspended async steps.")
          style 20 fill:#312e81,stroke:#818cf8,color:#f8fafc
          21("AdminOperationsUseCase
[Component: Kotlin UseCase]
Executes DLQ replay, manual force-compensation, and time-travel execution resets.")
          style 21 fill:#312e81,stroke:#818cf8,color:#f8fafc
          22("TenantUseCase
[Component: Kotlin UseCase]
Manages tenant lifecycle, status validation, and auto-provisioning.")
          style 22 fill:#312e81,stroke:#818cf8,color:#f8fafc
          23("FeatureFlagUseCase
[Component: Kotlin UseCase]
Evaluates deterministic rollout percentages and feature flag rules for workflow routing.")
          style 23 fill:#312e81,stroke:#818cf8,color:#f8fafc
          24("ProcessTimeoutsUseCase
[Component: Kotlin UseCase]
Claims expired WAIT_ASYNC executions and triggers timeout transitions or LIFO compensation.")
          style 24 fill:#312e81,stroke:#818cf8,color:#f8fafc
          25("ProcessStuckExecutionsUseCase
[Component: Kotlin UseCase]
Reclaims stale RUNNING executions whose lease/heartbeat expired via fencing tokens.")
          style 25 fill:#312e81,stroke:#818cf8,color:#f8fafc
        end

        subgraph group2 ["Domain"]
          style group2 fill:#0c1220,stroke:#cccccc,color:#cccccc,stroke-dasharray:5

          26("SagaEngine
[Component: Pure Kotlin]
Pure domain state machine executing steps, evaluating CEL transitions, pausing on WAIT_ASYNC/human tasks, and recording events.")
          style 26 fill:#064e3b,stroke:#10b981,color:#f8fafc
          27("CompensationEngine
[Component: Pure Kotlin]
Executes per-step compensations in strict LIFO order with idempotency and fencing tokens.")
          style 27 fill:#064e3b,stroke:#10b981,color:#f8fafc
          28("GraphValidator
[Component: Pure Kotlin]
Validates workflow DAGs for reachability, cycles, terminal states, and compensation references.")
          style 28 fill:#064e3b,stroke:#10b981,color:#f8fafc
          29("ConditionEvaluator
[Component: dev.cel:cel]
Compiles and evaluates Google CEL expressions against execution context and step outputs.")
          style 29 fill:#064e3b,stroke:#10b981,color:#f8fafc
          30("FeatureFlagEvaluator
[Component: Pure Kotlin]
Deterministic hashing and rule evaluation for canary rollouts and feature flags.")
          style 30 fill:#064e3b,stroke:#10b981,color:#f8fafc
          31("InputSchemaValidator
[Component: Pure Kotlin]
Validates workflow input payloads against declarative YAML schema constraints.")
          style 31 fill:#064e3b,stroke:#10b981,color:#f8fafc
          32("MermaidRenderer
[Component: Pure Kotlin]
Renders declarative WorkflowDefinition state machines into Mermaid flowchart diagrams.")
          style 32 fill:#064e3b,stroke:#10b981,color:#f8fafc
          33("JsonMerge
[Component: Pure Kotlin]
Deterministic deep JSON merge utility for accumulating step outputs into execution context.")
          style 33 fill:#064e3b,stroke:#10b981,color:#f8fafc
          34("UuidV7
[Component: Pure Kotlin]
Time-ordered UUIDv7 generator for B-tree index locality on executions and events.")
          style 34 fill:#064e3b,stroke:#10b981,color:#f8fafc
        end

        subgraph group3 ["Infrastructure"]
          style group3 fill:#0c1220,stroke:#cccccc,color:#cccccc,stroke-dasharray:5

          35("PostgresExecutionRepository
[Component: JDBC / HikariCP]
PostgreSQL repository for executions, event sourcing log, optimistic locking, and fencing tokens.")
          style 35 fill:#451a03,stroke:#f59e0b,color:#f8fafc
          36("PostgresOutboxRepository
[Component: JDBC / HikariCP]
Transactional outbox repository with lease-based claiming, backoff, and DLQ support.")
          style 36 fill:#451a03,stroke:#f59e0b,color:#f8fafc
          37("PostgresAuxiliaryRepositories
[Component: JDBC / HikariCP]
Repositories for workflow definitions, tenants, feature flags, task queues, signals, human tasks, and partitioned audit logs.")
          style 37 fill:#451a03,stroke:#f59e0b,color:#f8fafc
          38("KtorActionDispatcher
[Component: Ktor Client CIO]
Dispatches outbound HTTP step and compensation calls with SSRF guard, W3C trace propagation, and exponential backoff.")
          style 38 fill:#451a03,stroke:#f59e0b,color:#f8fafc
          39("Resilience4j
[Component: Resilience4j]
Per-host CircuitBreaker and Bulkhead isolation protecting downstream HTTP dispatches.")
          style 39 fill:#451a03,stroke:#f59e0b,color:#f8fafc
          40("JwtVerifier
[Component: JWT / JWKS]
Verifies HS256 or RS256 OIDC/JWKS JWTs and extracts tenantId and SecRole claims.")
          style 40 fill:#451a03,stroke:#f59e0b,color:#f8fafc
          41("SensitiveDataProtector
[Component: AES-256-GCM]
Masks PII fields (MASK_FIELDS) in logs/events and encrypts payloads via AES-256-GCM key ring rotation.")
          style 41 fill:#451a03,stroke:#f59e0b,color:#f8fafc
          42("MicrometerSagaMetrics
[Component: Micrometer / Prometheus]
Publishes saga execution, step latency, compensation, and Resilience4j metrics to Prometheus.")
          style 42 fill:#451a03,stroke:#f59e0b,color:#f8fafc
          43("OpaPolicyEvaluator
[Component: Ktor Client / OPA]
Calls external OPA Policy Engine to authorize privileged Admin operations.")
          style 43 fill:#451a03,stroke:#f59e0b,color:#f8fafc
          44("YamlWorkflowLoader
[Component: kaml / YAML]
Loads and validates YAML workflow definitions from classpath and GitOps directories.")
          style 44 fill:#451a03,stroke:#f59e0b,color:#f8fafc
        end

        subgraph group4 ["Interfaces"]
          style group4 fill:#0c1220,stroke:#cccccc,color:#cccccc,stroke-dasharray:5

          10("WorkflowRoutes
[Component: Ktor Routing]
REST endpoints for starting workflows (POST /v1/workflows/{name}/executions) and resuming async sagas (POST /v1/workflows/resume/{correlationId}).")
          style 10 fill:#0c4a6e,stroke:#38bdf8,color:#f8fafc
          11("AdminRoutes
[Component: Ktor Routing]
Admin REST endpoints for stats, DLQ replay, outbox inspection, force compensation, and time-travel reset.")
          style 11 fill:#0c4a6e,stroke:#38bdf8,color:#f8fafc
          12("TaskAndSignalRoutes
[Component: Ktor Routing]
REST endpoints for external task queue polling/completion and workflow signal delivery.")
          style 12 fill:#0c4a6e,stroke:#38bdf8,color:#f8fafc
          13("HumanTaskAndStudioRoutes
[Component: Ktor Routing]
REST endpoints for human-in-the-loop task approvals and Workflow Studio YAML validation/preview.")
          style 13 fill:#0c4a6e,stroke:#38bdf8,color:#f8fafc
          14("TenantRoutes
[Component: Ktor Routing]
REST endpoints for multi-tenant registration, status management, and STRICT/AUTO_PROVISION tenancy.")
          style 14 fill:#0c4a6e,stroke:#38bdf8,color:#f8fafc
          15("FeatureFlagRoutes
[Component: Ktor Routing]
REST endpoints for deterministic feature flags and canary workflow rollouts.")
          style 15 fill:#0c4a6e,stroke:#38bdf8,color:#f8fafc
          16("ExecutionQueryRoutes
[Component: Ktor Routing]
REST endpoints for querying execution snapshots, event timelines, and keyset-paginated lists.")
          style 16 fill:#0c4a6e,stroke:#38bdf8,color:#f8fafc
          17("DocsRoutes
[Component: Ktor Routing]
Serves OpenAPI 3.1 (/docs, /openapi.yaml) and AsyncAPI (/asyncapi, /asyncapi.yaml) documentation.")
          style 17 fill:#0c4a6e,stroke:#38bdf8,color:#f8fafc
          18("NetivotGrpcServer
[Component: gRPC / Protobuf]
Optional gRPC server for high-throughput start, resume, query, and task queue operations with JWT interceptor.")
          style 18 fill:#0c4a6e,stroke:#38bdf8,color:#f8fafc
        end

      end

      45["CNCF Admin Console
[Container: HTML, Tailwind CSS, Mermaid.js]
Air-gap safe single-page application served at /admin with live Mermaid DAGs, execution timelines, signals, and time-travel reset."]
      style 45 fill:#1e293b,stroke:#818cf8,color:#f8fafc
      46["Background Workers
[Container: Kotlin Coroutines, Kafka Client]
In-process coroutine workers: TimeoutSchedulerWorker, ReaperWorker, OutboxPublisherWorker, RetentionWorker, and KafkaIngressWorker."]
      style 46 fill:#1e293b,stroke:#f59e0b,color:#f8fafc
      47[("PostgreSQL 16
[Container: PostgreSQL 16]
Relational store with Flyway migrations (V1-V18) for executions, workflow_events, outbox, task_queue, signals, human_tasks, tenants, feature_flags, and partitioned audit_log.")]
      style 47 fill:#0f172a,stroke:#10b981,color:#f8fafc
      49["netivot-sdk & Polyglot SDKs
[Container: Kotlin, Java, Go, TS, PHP]
Client libraries for Kotlin, Java 21, Go, TypeScript, and PHP 8.2+ with automatic Idempotency-Key and retry/backoff."]
      style 49 fill:#1e293b,stroke:#38bdf8,color:#f8fafc
    end

    15-. "Delegates flag operations
" .->23
    46-. "Polls expired WAIT_ASYNC timeouts
" .->24
    46-. "Reclaims stale RUNNING executions
" .->25
    46-. "Starts Kafka-ingested workflows
" .->19
    46-. "Resumes Kafka-ingested callbacks
" .->20
    19-. "Validates ACTIVE tenant
" .->22
    19-. "Resolves workflow version/flag
" .->23
    19-. "Starts saga execution
" .->26
    19-. "Checks idempotency & persists state
" .->35
    19-. "Records start metrics
" .->42
    20-. "Validates tenant
" .->22
    20-. "Resumes suspended execution
" .->26
    20-. "Loads & saves with optimistic lock
" .->35
    24-. "Triggers timeout transition or compensation
" .->26
    24-. "Claims expired executions
" .->35
    25-. "Reclaims and advances/compensates stuck sagas
" .->26
    25-. "Acquires fencing token lease
" .->35
    21-. "Triggers time-travel reset
" .->26
    21-. "Triggers force-compensation
" .->27
    21-. "Replays DLQ outbox messages
" .->36
    23-. "Evaluates deterministic rollout rules
" .->30
    23-. "Evaluates CEL targeting rules
" .->29
    23-. "Reads/writes feature flags
" .->37
    22-. "Reads/writes tenants
" .->37
    26-. "Evaluates CEL transition & branching expressions
" .->29
    26-. "Validates input payload schema
" .->31
    26-. "Triggers LIFO rollback on failure/timeout
" .->27
    26-. "Merges step outputs into context
" .->33
    26-. "Generates time-ordered IDs
" .->34
    26-. "Dispatches forward HTTP step actions
" .->38
    26-. "Persists execution & execution_events
" .->35
    26-. "Records step & saga duration metrics
" .->42
    27-. "Dispatches LIFO compensation HTTP actions
" .->38
    27-. "Records compensation events
" .->35
    27-. "Records compensation metrics
" .->42
    44-. "Validates DAG & reachability
" .->28
    28-. "Syntax-checks CEL expressions
" .->29
    13-. "Renders Mermaid DAG
" .->32
    35-. "Masks PII & encrypts AES-256-GCM payloads
" .->41
    36-. "Encrypts/decrypts outbox payloads
" .->41
    35-. "Reads/writes executions & workflow_events
[JDBC]" .->47
    36-. "Reads/writes transactional outbox
[JDBC]" .->47
    37-. "Reads/writes definitions, tenants, flags, tasks, signals, audit_log
[JDBC]" .->47
    38-. "Executes within CircuitBreaker & Bulkhead
" .->39
    39-. "Forwards HTTP calls with W3C traceparent
[HTTPS / JSON]" .->3
    42-. "Exposes Prometheus /metrics & OTLP spans
[HTTP / OTLP]" .->6
    1-. "Inspects DAGs, timelines, DLQ, and triggers resets
[HTTPS (/admin)]" .->45
    2-. "Uses typed client API with retries and idempotency
[In-process]" .->49
    46-. "Claims timeouts, stale leases, outbox messages, and purges retention data
[JDBC / PostgreSQL]" .->47
    46-. "Delivers CloudEvents 1.0 webhook outbox notifications
[HTTPS / JSON]" .->3
    2-. "POST /v1/workflows/{name}/executions & /resume/{correlationId}
[HTTPS / JSON]" .->10
    2-. "GET /v1/executions/{id}
[HTTPS / JSON]" .->16
    2-. "Polls/completes tasks and sends signals
[HTTPS / JSON]" .->12
    2-. "StartWorkflow / ResumeWorkflow / GetExecution
[gRPC]" .->18
    49-. "Starts and resumes sagas
[HTTPS / JSON]" .->10
    49-. "Queries execution state
[HTTPS / JSON]" .->16
    45-. "Stats, DLQ replay, force-compensate, time-travel reset
[HTTPS / JSON]" .->11
    45-. "Human task approvals & Studio YAML preview
[HTTPS / JSON]" .->13
    45-. "Manages tenants
[HTTPS / JSON]" .->14
    45-. "Manages feature flags
[HTTPS / JSON]" .->15
    45-. "Queries executions & event timelines
[HTTPS / JSON]" .->16
    1-. "Views OpenAPI (/docs) & AsyncAPI (/asyncapi)
[HTTPS]" .->17
    10-. "Authenticates & extracts AuthPrincipal
" .->40
    11-. "Authenticates SEC_ADMIN role
" .->40
    11-. "Authorizes sensitive admin actions
" .->43
    43-. "POST /v1/data/netivot/authz
[HTTP / JSON]" .->7
    40-. "Fetches JWKS
[HTTPS]" .->5
    10-. "Delegates start
" .->19
    10-. "Delegates async resume
" .->20
    18-. "Delegates gRPC start
" .->19
    18-. "Delegates gRPC resume
" .->20
    11-. "Delegates replay, compensate, reset
" .->21
    12-. "Resumes on task/signal completion
" .->20
    13-. "Resumes on human approval
" .->20
    13-. "Validates Studio YAML
" .->44
    14-. "Delegates tenant operations
" .->22

  end
```

## Dynamic View 1 — Async Saga Happy Path

```mermaid
graph LR
  linkStyle default fill:#0c1220,color:#e2e8f0

  subgraph diagram ["Dynamic View: Netivot"]
    style diagram fill:transparent,stroke:transparent

    subgraph 8 ["Netivot"]
      style 8 fill:#0c1220,stroke:#38bdf8,color:#38bdf8

      46["Background Workers
[Container: Kotlin Coroutines, Kafka Client]
In-process coroutine workers: TimeoutSchedulerWorker, ReaperWorker, OutboxPublisherWorker, RetentionWorker, and KafkaIngressWorker."]
      style 46 fill:#1e293b,stroke:#f59e0b,color:#f8fafc
      47[("PostgreSQL 16
[Container: PostgreSQL 16]
Relational store with Flyway migrations (V1-V18) for executions, workflow_events, outbox, task_queue, signals, human_tasks, tenants, feature_flags, and partitioned audit_log.")]
      style 47 fill:#0f172a,stroke:#10b981,color:#f8fafc
      9("netivot-server
[Container: Kotlin 2.1, Ktor 3 (Netty), gRPC]
Clean Architecture saga coordinator exposing REST (OpenAPI 3.1), gRPC, /health/*, and /metrics endpoints.")
      style 9 fill:#0f172a,stroke:#38bdf8,color:#f8fafc
    end

    2["Client Microservices
[Software System]
Triggers workflows, polls execution status, and delivers async resume callbacks or task/signal completions."]
    style 2 fill:#1e293b,stroke:#64748b,color:#e2e8f0
    3["Downstream HTTP Services
[Software System]
External domain microservices (e.g., Ledger, SPI, Pix Core) and webhook endpoints invoked by saga steps and compensations."]
    style 3 fill:#1e293b,stroke:#64748b,color:#e2e8f0
    4["Apache Kafka
[Software System]
Optional event streaming backbone for asynchronous workflow ingress (start/resume) and CloudEvents outbox publishing."]
    style 4 fill:#1e293b,stroke:#64748b,color:#e2e8f0

    2-. "1. POST /v1/workflows/pix-cashout/executions (Idempotency-Key, X-Correlation-Id)
[HTTPS / gRPC]" .->9
    9-. "2. Persist execution (RUNNING) & VALIDATE_ACCOUNT / HOLD_FUNDS events
[JDBC / PostgreSQL]" .->47
    9-. "3. Execute synchronous steps (VALIDATE_ACCOUNT -> HOLD_FUNDS)
[HTTPS / JSON]" .->3
    9-. "4. Dispatch async step (DISPATCH_SPI)
[HTTPS / JSON]" .->3
    9-. "5. Suspend at WAIT_ASYNC (HTTP 202 Accepted returned to client)
[JDBC / PostgreSQL]" .->47
    2-. "6. POST /v1/workflows/resume/{correlationId} (SPI_CONFIRMED)
[HTTPS / gRPC]" .->9
    9-. "7. Optimistic lock & resume execution
[JDBC / PostgreSQL]" .->47
    9-. "8. Execute SETTLE_LEDGER
[HTTPS / JSON]" .->3
    9-. "9. Mark COMPLETED_END & enqueue outbox event (HTTP 200 OK)
[JDBC / PostgreSQL]" .->47
    46-. "10. Claim & mark outbox message published
[JDBC / PostgreSQL]" .->47
    46-. "11. Publish CloudEvents 1.0 completion event
[Kafka Protocol]" .->4

  end
```

## Dynamic View 2 — Timeout & LIFO Compensation

```mermaid
graph LR
  linkStyle default fill:#0c1220,color:#e2e8f0

  subgraph diagram ["Dynamic View: Netivot"]
    style diagram fill:transparent,stroke:transparent

    subgraph 8 ["Netivot"]
      style 8 fill:#0c1220,stroke:#38bdf8,color:#38bdf8

      46["Background Workers
[Container: Kotlin Coroutines, Kafka Client]
In-process coroutine workers: TimeoutSchedulerWorker, ReaperWorker, OutboxPublisherWorker, RetentionWorker, and KafkaIngressWorker."]
      style 46 fill:#1e293b,stroke:#f59e0b,color:#f8fafc
      47[("PostgreSQL 16
[Container: PostgreSQL 16]
Relational store with Flyway migrations (V1-V18) for executions, workflow_events, outbox, task_queue, signals, human_tasks, tenants, feature_flags, and partitioned audit_log.")]
      style 47 fill:#0f172a,stroke:#10b981,color:#f8fafc
      9("netivot-server
[Container: Kotlin 2.1, Ktor 3 (Netty), gRPC]
Clean Architecture saga coordinator exposing REST (OpenAPI 3.1), gRPC, /health/*, and /metrics endpoints.")
      style 9 fill:#0f172a,stroke:#38bdf8,color:#f8fafc
    end

    3["Downstream HTTP Services
[Software System]
External domain microservices (e.g., Ledger, SPI, Pix Core) and webhook endpoints invoked by saga steps and compensations."]
    style 3 fill:#1e293b,stroke:#64748b,color:#e2e8f0

    46-. "1. TimeoutSchedulerWorker polls expired WAIT_ASYNC executions
[JDBC / PostgreSQL]" .->47
    46-. "2. Invoke ProcessTimeoutsUseCase
[In-process]" .->9
    9-. "3. Transition execution to COMPENSATING & acquire fencing token
[JDBC / PostgreSQL]" .->47
    9-. "4. Execute LIFO compensations (reverse order of completed steps)
[HTTPS / JSON]" .->3
    9-. "5. Record compensation events, mark COMPENSATED, & enqueue outbox event
[JDBC / PostgreSQL]" .->47
    46-. "6. OutboxPublisherWorker claims outbox message
[JDBC / PostgreSQL]" .->47
    46-. "7. Deliver CloudEvents 1.0 webhook notification
[HTTPS / JSON]" .->3

  end
```

## Deployment View — Kubernetes / Helm

```mermaid
graph LR
  linkStyle default fill:#0c1220,color:#e2e8f0

  subgraph diagram ["Deployment View: Netivot - Kubernetes"]
    style diagram fill:transparent,stroke:transparent

    subgraph 146 ["Kubernetes Cluster"]
      style 146 fill:#0c1220,stroke:#444444,color:#f8fafc

      subgraph 147 ["netivot-system Namespace"]
        style 147 fill:#0c1220,stroke:#444444,color:#f8fafc

        subgraph 148 ["Netivot Pod (HPA 2..10 / KEDA 2..20)"]
          style 148 fill:#0c1220,stroke:#444444,color:#f8fafc

          149("netivot-server
[Container: Kotlin 2.1, Ktor 3 (Netty), gRPC]
Clean Architecture saga coordinator exposing REST (OpenAPI 3.1), gRPC, /health/*, and /metrics endpoints.")
          style 149 fill:#0f172a,stroke:#38bdf8,color:#f8fafc
          150["Background Workers
[Container: Kotlin Coroutines, Kafka Client]
In-process coroutine workers: TimeoutSchedulerWorker, ReaperWorker, OutboxPublisherWorker, RetentionWorker, and KafkaIngressWorker."]
          style 150 fill:#1e293b,stroke:#f59e0b,color:#f8fafc
          152["CNCF Admin Console
[Container: HTML, Tailwind CSS, Mermaid.js]
Air-gap safe single-page application served at /admin with live Mermaid DAGs, execution timelines, signals, and time-travel reset."]
          style 152 fill:#1e293b,stroke:#818cf8,color:#f8fafc
        end

        subgraph 154 ["PostgreSQL 16"]
          style 154 fill:#0c1220,stroke:#444444,color:#f8fafc

          155[("PostgreSQL 16
[Container: PostgreSQL 16]
Relational store with Flyway migrations (V1-V18) for executions, workflow_events, outbox, task_queue, signals, human_tasks, tenants, feature_flags, and partitioned audit_log.")]
          style 155 fill:#0f172a,stroke:#10b981,color:#f8fafc
        end

        subgraph 158 ["Kafka Cluster (Optional)"]
          style 158 fill:#0c1220,stroke:#444444,color:#f8fafc

          159["Apache Kafka
[Software System]
Optional event streaming backbone for asynchronous workflow ingress (start/resume) and CloudEvents outbox publishing."]
          style 159 fill:#1e293b,stroke:#64748b,color:#e2e8f0
        end

        subgraph 161 ["Observability Stack"]
          style 161 fill:#0c1220,stroke:#444444,color:#f8fafc

          162["Observability Stack
[Software System]
Prometheus (scraping /metrics), Grafana dashboards, and OpenTelemetry Collector (OTLP gRPC traces)."]
          style 162 fill:#1e293b,stroke:#64748b,color:#e2e8f0
        end

        subgraph 165 ["OPA Sidecar / Service (Optional)"]
          style 165 fill:#0c1220,stroke:#444444,color:#f8fafc

          166["OPA Policy Engine
[Software System]
Optional Open Policy Agent evaluating fine-grained RBAC/ABAC policies for sensitive Admin operations."]
          style 166 fill:#1e293b,stroke:#64748b,color:#e2e8f0
        end

      end

    end

    150-. "Invokes ProcessTimeouts, ProcessStuckExecutions, StartWorkflow, and ResumeAsyncWorkflow use cases
[In-process]" .->149
    152-. "Calls Admin, Studio, ExecutionQuery, Tenant, and Flag APIs
[HTTPS / JSON]" .->149
    149-. "Reads/writes executions, events, outbox, definitions, tenants, flags, tasks, signals
[JDBC / PostgreSQL]" .->155
    150-. "Claims timeouts, stale leases, outbox messages, and purges retention data
[JDBC / PostgreSQL]" .->155
    150-. "Consumes netivot.workflow.start/resume and publishes to netivot.saga.events
[Kafka Protocol]" .->159
    162-. "Scrapes /metrics
[HTTP]" .->149
    149-. "Exports OTLP traces
[OTLP gRPC]" .->162
    149-. "Evaluates Admin authorization policies
[HTTP / JSON]" .->166

  end
```





