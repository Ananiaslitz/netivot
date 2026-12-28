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
  linkStyle default fill:#ffffff

  subgraph diagram ["System Context View: Netivot"]
    style diagram fill:#ffffff,stroke:#ffffff

    1["<div style='font-weight: bold'>Platform Engineer / SRE</div><div style='font-size: 70%; margin-top: 0px'>[Person]</div><div style='font-size: 80%; margin-top:10px'>Authors YAML + CEL workflows,<br />monitors sagas, manages<br />tenants/flags, and triggers<br />DLQ replays or time-travel<br />resets.</div>"]
    style 1 fill:#1e293b,stroke:#38bdf8,color:#f8fafc
    2["<div style='font-weight: bold'>Client Microservices</div><div style='font-size: 70%; margin-top: 0px'>[Software System]</div><div style='font-size: 80%; margin-top:10px'>Triggers workflows, polls<br />execution status, and<br />delivers async resume<br />callbacks or task/signal<br />completions.</div>"]
    style 2 fill:#1e293b,stroke:#64748b,color:#e2e8f0
    3["<div style='font-weight: bold'>Downstream HTTP Services</div><div style='font-size: 70%; margin-top: 0px'>[Software System]</div><div style='font-size: 80%; margin-top:10px'>External domain microservices<br />(e.g., Ledger, SPI, Pix Core)<br />and webhook endpoints invoked<br />by saga steps and<br />compensations.</div>"]
    style 3 fill:#1e293b,stroke:#64748b,color:#e2e8f0
    4["<div style='font-weight: bold'>Apache Kafka</div><div style='font-size: 70%; margin-top: 0px'>[Software System]</div><div style='font-size: 80%; margin-top:10px'>Optional event streaming<br />backbone for asynchronous<br />workflow ingress<br />(start/resume) and<br />CloudEvents outbox<br />publishing.</div>"]
    style 4 fill:#1e293b,stroke:#64748b,color:#e2e8f0
    5["<div style='font-weight: bold'>OIDC / JWKS Identity Provider</div><div style='font-size: 70%; margin-top: 0px'>[Software System]</div><div style='font-size: 80%; margin-top:10px'>External identity provider<br />issuing RS256 JWTs and<br />serving JWKS public keys for<br />RBAC (SEC_VIEWER,<br />SEC_EXECUTOR, SEC_ADMIN).</div>"]
    style 5 fill:#1e293b,stroke:#64748b,color:#e2e8f0
    6["<div style='font-weight: bold'>Observability Stack</div><div style='font-size: 70%; margin-top: 0px'>[Software System]</div><div style='font-size: 80%; margin-top:10px'>Prometheus (scraping<br />/metrics), Grafana<br />dashboards, and OpenTelemetry<br />Collector (OTLP gRPC traces).</div>"]
    style 6 fill:#1e293b,stroke:#64748b,color:#e2e8f0
    7["<div style='font-weight: bold'>OPA Policy Engine</div><div style='font-size: 70%; margin-top: 0px'>[Software System]</div><div style='font-size: 80%; margin-top:10px'>Optional Open Policy Agent<br />evaluating fine-grained<br />RBAC/ABAC policies for<br />sensitive Admin operations.</div>"]
    style 7 fill:#1e293b,stroke:#64748b,color:#e2e8f0
    8["<div style='font-weight: bold'>Netivot</div><div style='font-size: 70%; margin-top: 0px'>[Software System]</div><div style='font-size: 80%; margin-top:10px'>PostgreSQL-native declarative<br />Saga Execution Coordinator<br />(SEC) driven by YAML + CEL<br />state machines with<br />guaranteed LIFO compensation.</div>"]
    style 8 fill:#0f172a,stroke:#38bdf8,color:#f8fafc

    1-. "<div>Monitors sagas, manages<br />tenants/flags, validates<br />YAML, and triggers<br />resets/replays</div><div style='font-size: 70%'>[HTTPS / CLI]</div>" .->8
    2-. "<div>Starts and resumes sagas,<br />polls status, completes<br />tasks/signals</div><div style='font-size: 70%'>[REST / gRPC / SDK]</div>" .->8
    8-. "<div>Executes forward HTTP steps,<br />LIFO compensations, and<br />webhook outbox events</div><div style='font-size: 70%'>[HTTPS / JSON]</div>" .->3
    8-. "<div>Consumes start/resume<br />commands and publishes<br />CloudEvents 1.0 outbox<br />messages</div><div style='font-size: 70%'>[Kafka Protocol]</div>" .->4
    8-. "<div>Fetches JWKS public keys to<br />verify RS256 JWT tokens</div><div style='font-size: 70%'>[HTTPS / JWKS]</div>" .->5
    6-. "<div>Scrapes Prometheus metrics<br />from /metrics</div><div style='font-size: 70%'>[HTTP]</div>" .->8
    8-. "<div>Exports distributed traces<br />via OTLP gRPC</div><div style='font-size: 70%'>[OTLP gRPC]</div>" .->6
    8-. "<div>Evaluates RBAC/ABAC policies<br />for Admin operations</div><div style='font-size: 70%'>[HTTP / JSON]</div>" .->7

  end
```

## C4 Level 2 — Containers

```mermaid
graph LR
  linkStyle default fill:#ffffff

  subgraph diagram ["Container View: Netivot"]
    style diagram fill:#ffffff,stroke:#ffffff

    1["<div style='font-weight: bold'>Platform Engineer / SRE</div><div style='font-size: 70%; margin-top: 0px'>[Person]</div><div style='font-size: 80%; margin-top:10px'>Authors YAML + CEL workflows,<br />monitors sagas, manages<br />tenants/flags, and triggers<br />DLQ replays or time-travel<br />resets.</div>"]
    style 1 fill:#1e293b,stroke:#38bdf8,color:#f8fafc
    2["<div style='font-weight: bold'>Client Microservices</div><div style='font-size: 70%; margin-top: 0px'>[Software System]</div><div style='font-size: 80%; margin-top:10px'>Triggers workflows, polls<br />execution status, and<br />delivers async resume<br />callbacks or task/signal<br />completions.</div>"]
    style 2 fill:#1e293b,stroke:#64748b,color:#e2e8f0
    3["<div style='font-weight: bold'>Downstream HTTP Services</div><div style='font-size: 70%; margin-top: 0px'>[Software System]</div><div style='font-size: 80%; margin-top:10px'>External domain microservices<br />(e.g., Ledger, SPI, Pix Core)<br />and webhook endpoints invoked<br />by saga steps and<br />compensations.</div>"]
    style 3 fill:#1e293b,stroke:#64748b,color:#e2e8f0
    4["<div style='font-weight: bold'>Apache Kafka</div><div style='font-size: 70%; margin-top: 0px'>[Software System]</div><div style='font-size: 80%; margin-top:10px'>Optional event streaming<br />backbone for asynchronous<br />workflow ingress<br />(start/resume) and<br />CloudEvents outbox<br />publishing.</div>"]
    style 4 fill:#1e293b,stroke:#64748b,color:#e2e8f0
    5["<div style='font-weight: bold'>OIDC / JWKS Identity Provider</div><div style='font-size: 70%; margin-top: 0px'>[Software System]</div><div style='font-size: 80%; margin-top:10px'>External identity provider<br />issuing RS256 JWTs and<br />serving JWKS public keys for<br />RBAC (SEC_VIEWER,<br />SEC_EXECUTOR, SEC_ADMIN).</div>"]
    style 5 fill:#1e293b,stroke:#64748b,color:#e2e8f0
    6["<div style='font-weight: bold'>Observability Stack</div><div style='font-size: 70%; margin-top: 0px'>[Software System]</div><div style='font-size: 80%; margin-top:10px'>Prometheus (scraping<br />/metrics), Grafana<br />dashboards, and OpenTelemetry<br />Collector (OTLP gRPC traces).</div>"]
    style 6 fill:#1e293b,stroke:#64748b,color:#e2e8f0
    7["<div style='font-weight: bold'>OPA Policy Engine</div><div style='font-size: 70%; margin-top: 0px'>[Software System]</div><div style='font-size: 80%; margin-top:10px'>Optional Open Policy Agent<br />evaluating fine-grained<br />RBAC/ABAC policies for<br />sensitive Admin operations.</div>"]
    style 7 fill:#1e293b,stroke:#64748b,color:#e2e8f0

    subgraph 8 ["Netivot"]
      style 8 fill:#ffffff,stroke:#38bdf8,color:#38bdf8

      45["<div style='font-weight: bold'>CNCF Admin Console</div><div style='font-size: 70%; margin-top: 0px'>[Container: HTML, Tailwind CSS, Mermaid.js]</div><div style='font-size: 80%; margin-top:10px'>Air-gap safe single-page<br />application served at /admin<br />with live Mermaid DAGs,<br />execution timelines, signals,<br />and time-travel reset.</div>"]
      style 45 fill:#1e293b,stroke:#818cf8,color:#f8fafc
      46["<div style='font-weight: bold'>Background Workers</div><div style='font-size: 70%; margin-top: 0px'>[Container: Kotlin Coroutines, Kafka Client]</div><div style='font-size: 80%; margin-top:10px'>In-process coroutine workers:<br />TimeoutSchedulerWorker,<br />ReaperWorker,<br />OutboxPublisherWorker,<br />RetentionWorker, and<br />KafkaIngressWorker.</div>"]
      style 46 fill:#1e293b,stroke:#f59e0b,color:#f8fafc
      47[("<div style='font-weight: bold'>PostgreSQL 16</div><div style='font-size: 70%; margin-top: 0px'>[Container: PostgreSQL 16]</div><div style='font-size: 80%; margin-top:10px'>Relational store with Flyway<br />migrations (V1-V18) for<br />executions, workflow_events,<br />outbox, task_queue, signals,<br />human_tasks, tenants,<br />feature_flags, and<br />partitioned audit_log.</div>")]
      style 47 fill:#0f172a,stroke:#10b981,color:#f8fafc
      48("<div style='font-weight: bold'>netivot-cli</div><div style='font-size: 70%; margin-top: 0px'>[Container: Kotlin CLI]</div><div style='font-size: 80%; margin-top:10px'>Offline CLI for validating<br />YAML workflows, rendering<br />Mermaid DAGs, and evaluating<br />CEL expressions.</div>")
      style 48 fill:#334155,stroke:#94a3b8,color:#f8fafc
      49["<div style='font-weight: bold'>netivot-sdk & Polyglot SDKs</div><div style='font-size: 70%; margin-top: 0px'>[Container: Kotlin, Java, Go, TS, PHP]</div><div style='font-size: 80%; margin-top:10px'>Client libraries for Kotlin,<br />Java 21, Go, TypeScript, and<br />PHP 8.2+ with automatic<br />Idempotency-Key and<br />retry/backoff.</div>"]
      style 49 fill:#1e293b,stroke:#38bdf8,color:#f8fafc
      9("<div style='font-weight: bold'>netivot-server</div><div style='font-size: 70%; margin-top: 0px'>[Container: Kotlin 2.1, Ktor 3 (Netty), gRPC]</div><div style='font-size: 80%; margin-top:10px'>Clean Architecture saga<br />coordinator exposing REST<br />(OpenAPI 3.1), gRPC,<br />/health/*, and /metrics<br />endpoints.</div>")
      style 9 fill:#0f172a,stroke:#38bdf8,color:#f8fafc
    end

    1-. "<div>Inspects DAGs, timelines,<br />DLQ, and triggers resets</div><div style='font-size: 70%'>[HTTPS (/admin)]</div>" .->45
    1-. "<div>Validates YAML workflows,<br />renders Mermaid, evaluates<br />CEL offline</div><div style='font-size: 70%'>[CLI]</div>" .->48
    2-. "<div>Uses typed client API with<br />retries and idempotency</div><div style='font-size: 70%'>[In-process]</div>" .->49
    2-. "<div>Calls REST (/v1/*) or gRPC<br />APIs directly</div><div style='font-size: 70%'>[HTTPS / gRPC]</div>" .->9
    49-. "<div>Invokes saga start, resume,<br />query, and tenant endpoints</div><div style='font-size: 70%'>[HTTPS / JSON]</div>" .->9
    45-. "<div>Calls Admin, Studio,<br />ExecutionQuery, Tenant, and<br />Flag APIs</div><div style='font-size: 70%'>[HTTPS / JSON]</div>" .->9
    9-. "<div>Reads/writes executions,<br />events, outbox, definitions,<br />tenants, flags, tasks,<br />signals</div><div style='font-size: 70%'>[JDBC / PostgreSQL]</div>" .->47
    9-. "<div>Dispatches HTTP step actions<br />and LIFO compensations</div><div style='font-size: 70%'>[HTTPS / JSON]</div>" .->3
    9-. "<div>Fetches JWKS keys for JWT<br />verification</div><div style='font-size: 70%'>[HTTPS / JWKS]</div>" .->5
    9-. "<div>Evaluates Admin authorization<br />policies</div><div style='font-size: 70%'>[HTTP / JSON]</div>" .->7
    9-. "<div>Exports OTLP traces</div><div style='font-size: 70%'>[OTLP gRPC]</div>" .->6
    6-. "<div>Scrapes /metrics</div><div style='font-size: 70%'>[HTTP]</div>" .->9
    46-. "<div>Invokes ProcessTimeouts,<br />ProcessStuckExecutions,<br />StartWorkflow, and<br />ResumeAsyncWorkflow use cases</div><div style='font-size: 70%'>[In-process]</div>" .->9
    46-. "<div>Claims timeouts, stale<br />leases, outbox messages, and<br />purges retention data</div><div style='font-size: 70%'>[JDBC / PostgreSQL]</div>" .->47
    46-. "<div>Consumes<br />netivot.workflow.start/resume<br />and publishes to<br />netivot.saga.events</div><div style='font-size: 70%'>[Kafka Protocol]</div>" .->4
    46-. "<div>Delivers CloudEvents 1.0<br />webhook outbox notifications</div><div style='font-size: 70%'>[HTTPS / JSON]</div>" .->3

  end
```

## C4 Level 3 — Components (
etivot-server)

```mermaid
graph LR
  linkStyle default fill:#ffffff

  subgraph diagram ["Component View: Netivot - netivot-server"]
    style diagram fill:#ffffff,stroke:#ffffff

    1["<div style='font-weight: bold'>Platform Engineer / SRE</div><div style='font-size: 70%; margin-top: 0px'>[Person]</div><div style='font-size: 80%; margin-top:10px'>Authors YAML + CEL workflows,<br />monitors sagas, manages<br />tenants/flags, and triggers<br />DLQ replays or time-travel<br />resets.</div>"]
    style 1 fill:#1e293b,stroke:#38bdf8,color:#f8fafc

    2["<div style='font-weight: bold'>Client Microservices</div><div style='font-size: 70%; margin-top: 0px'>[Software System]</div><div style='font-size: 80%; margin-top:10px'>Triggers workflows, polls<br />execution status, and<br />delivers async resume<br />callbacks or task/signal<br />completions.</div>"]
    style 2 fill:#1e293b,stroke:#64748b,color:#e2e8f0
    3["<div style='font-weight: bold'>Downstream HTTP Services</div><div style='font-size: 70%; margin-top: 0px'>[Software System]</div><div style='font-size: 80%; margin-top:10px'>External domain microservices<br />(e.g., Ledger, SPI, Pix Core)<br />and webhook endpoints invoked<br />by saga steps and<br />compensations.</div>"]
    style 3 fill:#1e293b,stroke:#64748b,color:#e2e8f0
    5["<div style='font-weight: bold'>OIDC / JWKS Identity Provider</div><div style='font-size: 70%; margin-top: 0px'>[Software System]</div><div style='font-size: 80%; margin-top:10px'>External identity provider<br />issuing RS256 JWTs and<br />serving JWKS public keys for<br />RBAC (SEC_VIEWER,<br />SEC_EXECUTOR, SEC_ADMIN).</div>"]
    style 5 fill:#1e293b,stroke:#64748b,color:#e2e8f0
    6["<div style='font-weight: bold'>Observability Stack</div><div style='font-size: 70%; margin-top: 0px'>[Software System]</div><div style='font-size: 80%; margin-top:10px'>Prometheus (scraping<br />/metrics), Grafana<br />dashboards, and OpenTelemetry<br />Collector (OTLP gRPC traces).</div>"]
    style 6 fill:#1e293b,stroke:#64748b,color:#e2e8f0
    7["<div style='font-weight: bold'>OPA Policy Engine</div><div style='font-size: 70%; margin-top: 0px'>[Software System]</div><div style='font-size: 80%; margin-top:10px'>Optional Open Policy Agent<br />evaluating fine-grained<br />RBAC/ABAC policies for<br />sensitive Admin operations.</div>"]
    style 7 fill:#1e293b,stroke:#64748b,color:#e2e8f0

    subgraph 8 ["Netivot"]
      style 8 fill:#ffffff,stroke:#38bdf8,color:#38bdf8

      subgraph 9 ["netivot-server"]
        style 9 fill:#ffffff,stroke:#38bdf8,color:#38bdf8

        subgraph group1 ["Application"]
          style group1 fill:#ffffff,stroke:#cccccc,color:#cccccc,stroke-dasharray:5

          19("<div style='font-weight: bold'>StartWorkflowUseCase</div><div style='font-size: 70%; margin-top: 0px'>[Component: Kotlin UseCase]</div><div style='font-size: 80%; margin-top:10px'>Validates tenant/flags,<br />enforces idempotency,<br />acquires concurrency<br />semaphore, and starts<br />execution via SagaEngine.</div>")
          style 19 fill:#312e81,stroke:#818cf8,color:#f8fafc
          20("<div style='font-weight: bold'>ResumeAsyncWorkflowUseCase</div><div style='font-size: 70%; margin-top: 0px'>[Component: Kotlin UseCase]</div><div style='font-size: 80%; margin-top:10px'>Resolves execution by<br />correlationId, applies<br />optimistic locking, and<br />resumes suspended async<br />steps.</div>")
          style 20 fill:#312e81,stroke:#818cf8,color:#f8fafc
          21("<div style='font-weight: bold'>AdminOperationsUseCase</div><div style='font-size: 70%; margin-top: 0px'>[Component: Kotlin UseCase]</div><div style='font-size: 80%; margin-top:10px'>Executes DLQ replay, manual<br />force-compensation, and<br />time-travel execution resets.</div>")
          style 21 fill:#312e81,stroke:#818cf8,color:#f8fafc
          22("<div style='font-weight: bold'>TenantUseCase</div><div style='font-size: 70%; margin-top: 0px'>[Component: Kotlin UseCase]</div><div style='font-size: 80%; margin-top:10px'>Manages tenant lifecycle,<br />status validation, and<br />auto-provisioning.</div>")
          style 22 fill:#312e81,stroke:#818cf8,color:#f8fafc
          23("<div style='font-weight: bold'>FeatureFlagUseCase</div><div style='font-size: 70%; margin-top: 0px'>[Component: Kotlin UseCase]</div><div style='font-size: 80%; margin-top:10px'>Evaluates deterministic<br />rollout percentages and<br />feature flag rules for<br />workflow routing.</div>")
          style 23 fill:#312e81,stroke:#818cf8,color:#f8fafc
          24("<div style='font-weight: bold'>ProcessTimeoutsUseCase</div><div style='font-size: 70%; margin-top: 0px'>[Component: Kotlin UseCase]</div><div style='font-size: 80%; margin-top:10px'>Claims expired WAIT_ASYNC<br />executions and triggers<br />timeout transitions or LIFO<br />compensation.</div>")
          style 24 fill:#312e81,stroke:#818cf8,color:#f8fafc
          25("<div style='font-weight: bold'>ProcessStuckExecutionsUseCase</div><div style='font-size: 70%; margin-top: 0px'>[Component: Kotlin UseCase]</div><div style='font-size: 80%; margin-top:10px'>Reclaims stale RUNNING<br />executions whose<br />lease/heartbeat expired via<br />fencing tokens.</div>")
          style 25 fill:#312e81,stroke:#818cf8,color:#f8fafc
        end

        subgraph group2 ["Domain"]
          style group2 fill:#ffffff,stroke:#cccccc,color:#cccccc,stroke-dasharray:5

          26("<div style='font-weight: bold'>SagaEngine</div><div style='font-size: 70%; margin-top: 0px'>[Component: Pure Kotlin]</div><div style='font-size: 80%; margin-top:10px'>Pure domain state machine<br />executing steps, evaluating<br />CEL transitions, pausing on<br />WAIT_ASYNC/human tasks, and<br />recording events.</div>")
          style 26 fill:#064e3b,stroke:#10b981,color:#f8fafc
          27("<div style='font-weight: bold'>CompensationEngine</div><div style='font-size: 70%; margin-top: 0px'>[Component: Pure Kotlin]</div><div style='font-size: 80%; margin-top:10px'>Executes per-step<br />compensations in strict LIFO<br />order with idempotency and<br />fencing tokens.</div>")
          style 27 fill:#064e3b,stroke:#10b981,color:#f8fafc
          28("<div style='font-weight: bold'>GraphValidator</div><div style='font-size: 70%; margin-top: 0px'>[Component: Pure Kotlin]</div><div style='font-size: 80%; margin-top:10px'>Validates workflow DAGs for<br />reachability, cycles,<br />terminal states, and<br />compensation references.</div>")
          style 28 fill:#064e3b,stroke:#10b981,color:#f8fafc
          29("<div style='font-weight: bold'>ConditionEvaluator</div><div style='font-size: 70%; margin-top: 0px'>[Component: dev.cel:cel]</div><div style='font-size: 80%; margin-top:10px'>Compiles and evaluates Google<br />CEL expressions against<br />execution context and step<br />outputs.</div>")
          style 29 fill:#064e3b,stroke:#10b981,color:#f8fafc
          30("<div style='font-weight: bold'>FeatureFlagEvaluator</div><div style='font-size: 70%; margin-top: 0px'>[Component: Pure Kotlin]</div><div style='font-size: 80%; margin-top:10px'>Deterministic hashing and<br />rule evaluation for canary<br />rollouts and feature flags.</div>")
          style 30 fill:#064e3b,stroke:#10b981,color:#f8fafc
          31("<div style='font-weight: bold'>InputSchemaValidator</div><div style='font-size: 70%; margin-top: 0px'>[Component: Pure Kotlin]</div><div style='font-size: 80%; margin-top:10px'>Validates workflow input<br />payloads against declarative<br />YAML schema constraints.</div>")
          style 31 fill:#064e3b,stroke:#10b981,color:#f8fafc
          32("<div style='font-weight: bold'>MermaidRenderer</div><div style='font-size: 70%; margin-top: 0px'>[Component: Pure Kotlin]</div><div style='font-size: 80%; margin-top:10px'>Renders declarative<br />WorkflowDefinition state<br />machines into Mermaid<br />flowchart diagrams.</div>")
          style 32 fill:#064e3b,stroke:#10b981,color:#f8fafc
          33("<div style='font-weight: bold'>JsonMerge</div><div style='font-size: 70%; margin-top: 0px'>[Component: Pure Kotlin]</div><div style='font-size: 80%; margin-top:10px'>Deterministic deep JSON merge<br />utility for accumulating step<br />outputs into execution<br />context.</div>")
          style 33 fill:#064e3b,stroke:#10b981,color:#f8fafc
          34("<div style='font-weight: bold'>UuidV7</div><div style='font-size: 70%; margin-top: 0px'>[Component: Pure Kotlin]</div><div style='font-size: 80%; margin-top:10px'>Time-ordered UUIDv7 generator<br />for B-tree index locality on<br />executions and events.</div>")
          style 34 fill:#064e3b,stroke:#10b981,color:#f8fafc
        end

        subgraph group3 ["Infrastructure"]
          style group3 fill:#ffffff,stroke:#cccccc,color:#cccccc,stroke-dasharray:5

          35("<div style='font-weight: bold'>PostgresExecutionRepository</div><div style='font-size: 70%; margin-top: 0px'>[Component: JDBC / HikariCP]</div><div style='font-size: 80%; margin-top:10px'>PostgreSQL repository for<br />executions, event sourcing<br />log, optimistic locking, and<br />fencing tokens.</div>")
          style 35 fill:#451a03,stroke:#f59e0b,color:#f8fafc
          36("<div style='font-weight: bold'>PostgresOutboxRepository</div><div style='font-size: 70%; margin-top: 0px'>[Component: JDBC / HikariCP]</div><div style='font-size: 80%; margin-top:10px'>Transactional outbox<br />repository with lease-based<br />claiming, backoff, and DLQ<br />support.</div>")
          style 36 fill:#451a03,stroke:#f59e0b,color:#f8fafc
          37("<div style='font-weight: bold'>PostgresAuxiliaryRepositories</div><div style='font-size: 70%; margin-top: 0px'>[Component: JDBC / HikariCP]</div><div style='font-size: 80%; margin-top:10px'>Repositories for workflow<br />definitions, tenants, feature<br />flags, task queues, signals,<br />human tasks, and partitioned<br />audit logs.</div>")
          style 37 fill:#451a03,stroke:#f59e0b,color:#f8fafc
          38("<div style='font-weight: bold'>KtorActionDispatcher</div><div style='font-size: 70%; margin-top: 0px'>[Component: Ktor Client CIO]</div><div style='font-size: 80%; margin-top:10px'>Dispatches outbound HTTP step<br />and compensation calls with<br />SSRF guard, W3C trace<br />propagation, and exponential<br />backoff.</div>")
          style 38 fill:#451a03,stroke:#f59e0b,color:#f8fafc
          39("<div style='font-weight: bold'>Resilience4j</div><div style='font-size: 70%; margin-top: 0px'>[Component: Resilience4j]</div><div style='font-size: 80%; margin-top:10px'>Per-host CircuitBreaker and<br />Bulkhead isolation protecting<br />downstream HTTP dispatches.</div>")
          style 39 fill:#451a03,stroke:#f59e0b,color:#f8fafc
          40("<div style='font-weight: bold'>JwtVerifier</div><div style='font-size: 70%; margin-top: 0px'>[Component: JWT / JWKS]</div><div style='font-size: 80%; margin-top:10px'>Verifies HS256 or RS256<br />OIDC/JWKS JWTs and extracts<br />tenantId and SecRole claims.</div>")
          style 40 fill:#451a03,stroke:#f59e0b,color:#f8fafc
          41("<div style='font-weight: bold'>SensitiveDataProtector</div><div style='font-size: 70%; margin-top: 0px'>[Component: AES-256-GCM]</div><div style='font-size: 80%; margin-top:10px'>Masks PII fields<br />(MASK_FIELDS) in logs/events<br />and encrypts payloads via<br />AES-256-GCM key ring<br />rotation.</div>")
          style 41 fill:#451a03,stroke:#f59e0b,color:#f8fafc
          42("<div style='font-weight: bold'>MicrometerSagaMetrics</div><div style='font-size: 70%; margin-top: 0px'>[Component: Micrometer / Prometheus]</div><div style='font-size: 80%; margin-top:10px'>Publishes saga execution,<br />step latency, compensation,<br />and Resilience4j metrics to<br />Prometheus.</div>")
          style 42 fill:#451a03,stroke:#f59e0b,color:#f8fafc
          43("<div style='font-weight: bold'>OpaPolicyEvaluator</div><div style='font-size: 70%; margin-top: 0px'>[Component: Ktor Client / OPA]</div><div style='font-size: 80%; margin-top:10px'>Calls external OPA Policy<br />Engine to authorize<br />privileged Admin operations.</div>")
          style 43 fill:#451a03,stroke:#f59e0b,color:#f8fafc
          44("<div style='font-weight: bold'>YamlWorkflowLoader</div><div style='font-size: 70%; margin-top: 0px'>[Component: kaml / YAML]</div><div style='font-size: 80%; margin-top:10px'>Loads and validates YAML<br />workflow definitions from<br />classpath and GitOps<br />directories.</div>")
          style 44 fill:#451a03,stroke:#f59e0b,color:#f8fafc
        end

        subgraph group4 ["Interfaces"]
          style group4 fill:#ffffff,stroke:#cccccc,color:#cccccc,stroke-dasharray:5

          10("<div style='font-weight: bold'>WorkflowRoutes</div><div style='font-size: 70%; margin-top: 0px'>[Component: Ktor Routing]</div><div style='font-size: 80%; margin-top:10px'>REST endpoints for starting<br />workflows (POST<br />/v1/workflows/{name}/executions)<br />and resuming async sagas<br />(POST<br />/v1/workflows/resume/{correlationId}).</div>")
          style 10 fill:#0c4a6e,stroke:#38bdf8,color:#f8fafc
          11("<div style='font-weight: bold'>AdminRoutes</div><div style='font-size: 70%; margin-top: 0px'>[Component: Ktor Routing]</div><div style='font-size: 80%; margin-top:10px'>Admin REST endpoints for<br />stats, DLQ replay, outbox<br />inspection, force<br />compensation, and time-travel<br />reset.</div>")
          style 11 fill:#0c4a6e,stroke:#38bdf8,color:#f8fafc
          12("<div style='font-weight: bold'>TaskAndSignalRoutes</div><div style='font-size: 70%; margin-top: 0px'>[Component: Ktor Routing]</div><div style='font-size: 80%; margin-top:10px'>REST endpoints for external<br />task queue polling/completion<br />and workflow signal delivery.</div>")
          style 12 fill:#0c4a6e,stroke:#38bdf8,color:#f8fafc
          13("<div style='font-weight: bold'>HumanTaskAndStudioRoutes</div><div style='font-size: 70%; margin-top: 0px'>[Component: Ktor Routing]</div><div style='font-size: 80%; margin-top:10px'>REST endpoints for<br />human-in-the-loop task<br />approvals and Workflow Studio<br />YAML validation/preview.</div>")
          style 13 fill:#0c4a6e,stroke:#38bdf8,color:#f8fafc
          14("<div style='font-weight: bold'>TenantRoutes</div><div style='font-size: 70%; margin-top: 0px'>[Component: Ktor Routing]</div><div style='font-size: 80%; margin-top:10px'>REST endpoints for<br />multi-tenant registration,<br />status management, and<br />STRICT/AUTO_PROVISION<br />tenancy.</div>")
          style 14 fill:#0c4a6e,stroke:#38bdf8,color:#f8fafc
          15("<div style='font-weight: bold'>FeatureFlagRoutes</div><div style='font-size: 70%; margin-top: 0px'>[Component: Ktor Routing]</div><div style='font-size: 80%; margin-top:10px'>REST endpoints for<br />deterministic feature flags<br />and canary workflow rollouts.</div>")
          style 15 fill:#0c4a6e,stroke:#38bdf8,color:#f8fafc
          16("<div style='font-weight: bold'>ExecutionQueryRoutes</div><div style='font-size: 70%; margin-top: 0px'>[Component: Ktor Routing]</div><div style='font-size: 80%; margin-top:10px'>REST endpoints for querying<br />execution snapshots, event<br />timelines, and<br />keyset-paginated lists.</div>")
          style 16 fill:#0c4a6e,stroke:#38bdf8,color:#f8fafc
          17("<div style='font-weight: bold'>DocsRoutes</div><div style='font-size: 70%; margin-top: 0px'>[Component: Ktor Routing]</div><div style='font-size: 80%; margin-top:10px'>Serves OpenAPI 3.1 (/docs,<br />/openapi.yaml) and AsyncAPI<br />(/asyncapi, /asyncapi.yaml)<br />documentation.</div>")
          style 17 fill:#0c4a6e,stroke:#38bdf8,color:#f8fafc
          18("<div style='font-weight: bold'>NetivotGrpcServer</div><div style='font-size: 70%; margin-top: 0px'>[Component: gRPC / Protobuf]</div><div style='font-size: 80%; margin-top:10px'>Optional gRPC server for<br />high-throughput start,<br />resume, query, and task queue<br />operations with JWT<br />interceptor.</div>")
          style 18 fill:#0c4a6e,stroke:#38bdf8,color:#f8fafc
        end

      end

      45["<div style='font-weight: bold'>CNCF Admin Console</div><div style='font-size: 70%; margin-top: 0px'>[Container: HTML, Tailwind CSS, Mermaid.js]</div><div style='font-size: 80%; margin-top:10px'>Air-gap safe single-page<br />application served at /admin<br />with live Mermaid DAGs,<br />execution timelines, signals,<br />and time-travel reset.</div>"]
      style 45 fill:#1e293b,stroke:#818cf8,color:#f8fafc
      46["<div style='font-weight: bold'>Background Workers</div><div style='font-size: 70%; margin-top: 0px'>[Container: Kotlin Coroutines, Kafka Client]</div><div style='font-size: 80%; margin-top:10px'>In-process coroutine workers:<br />TimeoutSchedulerWorker,<br />ReaperWorker,<br />OutboxPublisherWorker,<br />RetentionWorker, and<br />KafkaIngressWorker.</div>"]
      style 46 fill:#1e293b,stroke:#f59e0b,color:#f8fafc
      47[("<div style='font-weight: bold'>PostgreSQL 16</div><div style='font-size: 70%; margin-top: 0px'>[Container: PostgreSQL 16]</div><div style='font-size: 80%; margin-top:10px'>Relational store with Flyway<br />migrations (V1-V18) for<br />executions, workflow_events,<br />outbox, task_queue, signals,<br />human_tasks, tenants,<br />feature_flags, and<br />partitioned audit_log.</div>")]
      style 47 fill:#0f172a,stroke:#10b981,color:#f8fafc
      49["<div style='font-weight: bold'>netivot-sdk & Polyglot SDKs</div><div style='font-size: 70%; margin-top: 0px'>[Container: Kotlin, Java, Go, TS, PHP]</div><div style='font-size: 80%; margin-top:10px'>Client libraries for Kotlin,<br />Java 21, Go, TypeScript, and<br />PHP 8.2+ with automatic<br />Idempotency-Key and<br />retry/backoff.</div>"]
      style 49 fill:#1e293b,stroke:#38bdf8,color:#f8fafc
    end

    15-. "<div>Delegates flag operations</div><div style='font-size: 70%'></div>" .->23
    46-. "<div>Polls expired WAIT_ASYNC<br />timeouts</div><div style='font-size: 70%'></div>" .->24
    46-. "<div>Reclaims stale RUNNING<br />executions</div><div style='font-size: 70%'></div>" .->25
    46-. "<div>Starts Kafka-ingested<br />workflows</div><div style='font-size: 70%'></div>" .->19
    46-. "<div>Resumes Kafka-ingested<br />callbacks</div><div style='font-size: 70%'></div>" .->20
    19-. "<div>Validates ACTIVE tenant</div><div style='font-size: 70%'></div>" .->22
    19-. "<div>Resolves workflow<br />version/flag</div><div style='font-size: 70%'></div>" .->23
    19-. "<div>Starts saga execution</div><div style='font-size: 70%'></div>" .->26
    19-. "<div>Checks idempotency & persists<br />state</div><div style='font-size: 70%'></div>" .->35
    19-. "<div>Records start metrics</div><div style='font-size: 70%'></div>" .->42
    20-. "<div>Validates tenant</div><div style='font-size: 70%'></div>" .->22
    20-. "<div>Resumes suspended execution</div><div style='font-size: 70%'></div>" .->26
    20-. "<div>Loads & saves with optimistic<br />lock</div><div style='font-size: 70%'></div>" .->35
    24-. "<div>Triggers timeout transition<br />or compensation</div><div style='font-size: 70%'></div>" .->26
    24-. "<div>Claims expired executions</div><div style='font-size: 70%'></div>" .->35
    25-. "<div>Reclaims and<br />advances/compensates stuck<br />sagas</div><div style='font-size: 70%'></div>" .->26
    25-. "<div>Acquires fencing token lease</div><div style='font-size: 70%'></div>" .->35
    21-. "<div>Triggers time-travel reset</div><div style='font-size: 70%'></div>" .->26
    21-. "<div>Triggers force-compensation</div><div style='font-size: 70%'></div>" .->27
    21-. "<div>Replays DLQ outbox messages</div><div style='font-size: 70%'></div>" .->36
    23-. "<div>Evaluates deterministic<br />rollout rules</div><div style='font-size: 70%'></div>" .->30
    23-. "<div>Evaluates CEL targeting rules</div><div style='font-size: 70%'></div>" .->29
    23-. "<div>Reads/writes feature flags</div><div style='font-size: 70%'></div>" .->37
    22-. "<div>Reads/writes tenants</div><div style='font-size: 70%'></div>" .->37
    26-. "<div>Evaluates CEL transition &<br />branching expressions</div><div style='font-size: 70%'></div>" .->29
    26-. "<div>Validates input payload<br />schema</div><div style='font-size: 70%'></div>" .->31
    26-. "<div>Triggers LIFO rollback on<br />failure/timeout</div><div style='font-size: 70%'></div>" .->27
    26-. "<div>Merges step outputs into<br />context</div><div style='font-size: 70%'></div>" .->33
    26-. "<div>Generates time-ordered IDs</div><div style='font-size: 70%'></div>" .->34
    26-. "<div>Dispatches forward HTTP step<br />actions</div><div style='font-size: 70%'></div>" .->38
    26-. "<div>Persists execution &<br />execution_events</div><div style='font-size: 70%'></div>" .->35
    26-. "<div>Records step & saga duration<br />metrics</div><div style='font-size: 70%'></div>" .->42
    27-. "<div>Dispatches LIFO compensation<br />HTTP actions</div><div style='font-size: 70%'></div>" .->38
    27-. "<div>Records compensation events</div><div style='font-size: 70%'></div>" .->35
    27-. "<div>Records compensation metrics</div><div style='font-size: 70%'></div>" .->42
    44-. "<div>Validates DAG & reachability</div><div style='font-size: 70%'></div>" .->28
    28-. "<div>Syntax-checks CEL expressions</div><div style='font-size: 70%'></div>" .->29
    13-. "<div>Renders Mermaid DAG</div><div style='font-size: 70%'></div>" .->32
    35-. "<div>Masks PII & encrypts<br />AES-256-GCM payloads</div><div style='font-size: 70%'></div>" .->41
    36-. "<div>Encrypts/decrypts outbox<br />payloads</div><div style='font-size: 70%'></div>" .->41
    35-. "<div>Reads/writes executions &<br />workflow_events</div><div style='font-size: 70%'>[JDBC]</div>" .->47
    36-. "<div>Reads/writes transactional<br />outbox</div><div style='font-size: 70%'>[JDBC]</div>" .->47
    37-. "<div>Reads/writes definitions,<br />tenants, flags, tasks,<br />signals, audit_log</div><div style='font-size: 70%'>[JDBC]</div>" .->47
    38-. "<div>Executes within<br />CircuitBreaker & Bulkhead</div><div style='font-size: 70%'></div>" .->39
    39-. "<div>Forwards HTTP calls with W3C<br />traceparent</div><div style='font-size: 70%'>[HTTPS / JSON]</div>" .->3
    42-. "<div>Exposes Prometheus /metrics &<br />OTLP spans</div><div style='font-size: 70%'>[HTTP / OTLP]</div>" .->6
    1-. "<div>Inspects DAGs, timelines,<br />DLQ, and triggers resets</div><div style='font-size: 70%'>[HTTPS (/admin)]</div>" .->45
    2-. "<div>Uses typed client API with<br />retries and idempotency</div><div style='font-size: 70%'>[In-process]</div>" .->49
    46-. "<div>Claims timeouts, stale<br />leases, outbox messages, and<br />purges retention data</div><div style='font-size: 70%'>[JDBC / PostgreSQL]</div>" .->47
    46-. "<div>Delivers CloudEvents 1.0<br />webhook outbox notifications</div><div style='font-size: 70%'>[HTTPS / JSON]</div>" .->3
    2-. "<div>POST<br />/v1/workflows/{name}/executions<br />& /resume/{correlationId}</div><div style='font-size: 70%'>[HTTPS / JSON]</div>" .->10
    2-. "<div>GET /v1/executions/{id}</div><div style='font-size: 70%'>[HTTPS / JSON]</div>" .->16
    2-. "<div>Polls/completes tasks and<br />sends signals</div><div style='font-size: 70%'>[HTTPS / JSON]</div>" .->12
    2-. "<div>StartWorkflow /<br />ResumeWorkflow / GetExecution</div><div style='font-size: 70%'>[gRPC]</div>" .->18
    49-. "<div>Starts and resumes sagas</div><div style='font-size: 70%'>[HTTPS / JSON]</div>" .->10
    49-. "<div>Queries execution state</div><div style='font-size: 70%'>[HTTPS / JSON]</div>" .->16
    45-. "<div>Stats, DLQ replay,<br />force-compensate, time-travel<br />reset</div><div style='font-size: 70%'>[HTTPS / JSON]</div>" .->11
    45-. "<div>Human task approvals & Studio<br />YAML preview</div><div style='font-size: 70%'>[HTTPS / JSON]</div>" .->13
    45-. "<div>Manages tenants</div><div style='font-size: 70%'>[HTTPS / JSON]</div>" .->14
    45-. "<div>Manages feature flags</div><div style='font-size: 70%'>[HTTPS / JSON]</div>" .->15
    45-. "<div>Queries executions & event<br />timelines</div><div style='font-size: 70%'>[HTTPS / JSON]</div>" .->16
    1-. "<div>Views OpenAPI (/docs) &<br />AsyncAPI (/asyncapi)</div><div style='font-size: 70%'>[HTTPS]</div>" .->17
    10-. "<div>Authenticates & extracts<br />AuthPrincipal</div><div style='font-size: 70%'></div>" .->40
    11-. "<div>Authenticates SEC_ADMIN role</div><div style='font-size: 70%'></div>" .->40
    11-. "<div>Authorizes sensitive admin<br />actions</div><div style='font-size: 70%'></div>" .->43
    43-. "<div>POST /v1/data/netivot/authz</div><div style='font-size: 70%'>[HTTP / JSON]</div>" .->7
    40-. "<div>Fetches JWKS</div><div style='font-size: 70%'>[HTTPS]</div>" .->5
    10-. "<div>Delegates start</div><div style='font-size: 70%'></div>" .->19
    10-. "<div>Delegates async resume</div><div style='font-size: 70%'></div>" .->20
    18-. "<div>Delegates gRPC start</div><div style='font-size: 70%'></div>" .->19
    18-. "<div>Delegates gRPC resume</div><div style='font-size: 70%'></div>" .->20
    11-. "<div>Delegates replay, compensate,<br />reset</div><div style='font-size: 70%'></div>" .->21
    12-. "<div>Resumes on task/signal<br />completion</div><div style='font-size: 70%'></div>" .->20
    13-. "<div>Resumes on human approval</div><div style='font-size: 70%'></div>" .->20
    13-. "<div>Validates Studio YAML</div><div style='font-size: 70%'></div>" .->44
    14-. "<div>Delegates tenant operations</div><div style='font-size: 70%'></div>" .->22

  end
```

## Dynamic View 1 — Async Saga Happy Path

```mermaid
graph LR
  linkStyle default fill:#ffffff

  subgraph diagram ["Dynamic View: Netivot"]
    style diagram fill:#ffffff,stroke:#ffffff

    subgraph 8 ["Netivot"]
      style 8 fill:#ffffff,stroke:#38bdf8,color:#38bdf8

      46["<div style='font-weight: bold'>Background Workers</div><div style='font-size: 70%; margin-top: 0px'>[Container: Kotlin Coroutines, Kafka Client]</div><div style='font-size: 80%; margin-top:10px'>In-process coroutine workers:<br />TimeoutSchedulerWorker,<br />ReaperWorker,<br />OutboxPublisherWorker,<br />RetentionWorker, and<br />KafkaIngressWorker.</div>"]
      style 46 fill:#1e293b,stroke:#f59e0b,color:#f8fafc
      47[("<div style='font-weight: bold'>PostgreSQL 16</div><div style='font-size: 70%; margin-top: 0px'>[Container: PostgreSQL 16]</div><div style='font-size: 80%; margin-top:10px'>Relational store with Flyway<br />migrations (V1-V18) for<br />executions, workflow_events,<br />outbox, task_queue, signals,<br />human_tasks, tenants,<br />feature_flags, and<br />partitioned audit_log.</div>")]
      style 47 fill:#0f172a,stroke:#10b981,color:#f8fafc
      9("<div style='font-weight: bold'>netivot-server</div><div style='font-size: 70%; margin-top: 0px'>[Container: Kotlin 2.1, Ktor 3 (Netty), gRPC]</div><div style='font-size: 80%; margin-top:10px'>Clean Architecture saga<br />coordinator exposing REST<br />(OpenAPI 3.1), gRPC,<br />/health/*, and /metrics<br />endpoints.</div>")
      style 9 fill:#0f172a,stroke:#38bdf8,color:#f8fafc
    end

    2["<div style='font-weight: bold'>Client Microservices</div><div style='font-size: 70%; margin-top: 0px'>[Software System]</div><div style='font-size: 80%; margin-top:10px'>Triggers workflows, polls<br />execution status, and<br />delivers async resume<br />callbacks or task/signal<br />completions.</div>"]
    style 2 fill:#1e293b,stroke:#64748b,color:#e2e8f0
    3["<div style='font-weight: bold'>Downstream HTTP Services</div><div style='font-size: 70%; margin-top: 0px'>[Software System]</div><div style='font-size: 80%; margin-top:10px'>External domain microservices<br />(e.g., Ledger, SPI, Pix Core)<br />and webhook endpoints invoked<br />by saga steps and<br />compensations.</div>"]
    style 3 fill:#1e293b,stroke:#64748b,color:#e2e8f0
    4["<div style='font-weight: bold'>Apache Kafka</div><div style='font-size: 70%; margin-top: 0px'>[Software System]</div><div style='font-size: 80%; margin-top:10px'>Optional event streaming<br />backbone for asynchronous<br />workflow ingress<br />(start/resume) and<br />CloudEvents outbox<br />publishing.</div>"]
    style 4 fill:#1e293b,stroke:#64748b,color:#e2e8f0

    2-. "<div>1. POST<br />/v1/workflows/pix-cashout/executions<br />(Idempotency-Key,<br />X-Correlation-Id)</div><div style='font-size: 70%'>[HTTPS / gRPC]</div>" .->9
    9-. "<div>2. Persist execution<br />(RUNNING) & VALIDATE_ACCOUNT<br />/ HOLD_FUNDS events</div><div style='font-size: 70%'>[JDBC / PostgreSQL]</div>" .->47
    9-. "<div>3. Execute synchronous steps<br />(VALIDATE_ACCOUNT -><br />HOLD_FUNDS)</div><div style='font-size: 70%'>[HTTPS / JSON]</div>" .->3
    9-. "<div>4. Dispatch async step<br />(DISPATCH_SPI)</div><div style='font-size: 70%'>[HTTPS / JSON]</div>" .->3
    9-. "<div>5. Suspend at WAIT_ASYNC<br />(HTTP 202 Accepted returned<br />to client)</div><div style='font-size: 70%'>[JDBC / PostgreSQL]</div>" .->47
    2-. "<div>6. POST<br />/v1/workflows/resume/{correlationId}<br />(SPI_CONFIRMED)</div><div style='font-size: 70%'>[HTTPS / gRPC]</div>" .->9
    9-. "<div>7. Optimistic lock & resume<br />execution</div><div style='font-size: 70%'>[JDBC / PostgreSQL]</div>" .->47
    9-. "<div>8. Execute SETTLE_LEDGER</div><div style='font-size: 70%'>[HTTPS / JSON]</div>" .->3
    9-. "<div>9. Mark COMPLETED_END &<br />enqueue outbox event (HTTP<br />200 OK)</div><div style='font-size: 70%'>[JDBC / PostgreSQL]</div>" .->47
    46-. "<div>10. Claim & mark outbox<br />message published</div><div style='font-size: 70%'>[JDBC / PostgreSQL]</div>" .->47
    46-. "<div>11. Publish CloudEvents 1.0<br />completion event</div><div style='font-size: 70%'>[Kafka Protocol]</div>" .->4

  end
```

## Dynamic View 2 — Timeout & LIFO Compensation

```mermaid
graph LR
  linkStyle default fill:#ffffff

  subgraph diagram ["Dynamic View: Netivot"]
    style diagram fill:#ffffff,stroke:#ffffff

    subgraph 8 ["Netivot"]
      style 8 fill:#ffffff,stroke:#38bdf8,color:#38bdf8

      46["<div style='font-weight: bold'>Background Workers</div><div style='font-size: 70%; margin-top: 0px'>[Container: Kotlin Coroutines, Kafka Client]</div><div style='font-size: 80%; margin-top:10px'>In-process coroutine workers:<br />TimeoutSchedulerWorker,<br />ReaperWorker,<br />OutboxPublisherWorker,<br />RetentionWorker, and<br />KafkaIngressWorker.</div>"]
      style 46 fill:#1e293b,stroke:#f59e0b,color:#f8fafc
      47[("<div style='font-weight: bold'>PostgreSQL 16</div><div style='font-size: 70%; margin-top: 0px'>[Container: PostgreSQL 16]</div><div style='font-size: 80%; margin-top:10px'>Relational store with Flyway<br />migrations (V1-V18) for<br />executions, workflow_events,<br />outbox, task_queue, signals,<br />human_tasks, tenants,<br />feature_flags, and<br />partitioned audit_log.</div>")]
      style 47 fill:#0f172a,stroke:#10b981,color:#f8fafc
      9("<div style='font-weight: bold'>netivot-server</div><div style='font-size: 70%; margin-top: 0px'>[Container: Kotlin 2.1, Ktor 3 (Netty), gRPC]</div><div style='font-size: 80%; margin-top:10px'>Clean Architecture saga<br />coordinator exposing REST<br />(OpenAPI 3.1), gRPC,<br />/health/*, and /metrics<br />endpoints.</div>")
      style 9 fill:#0f172a,stroke:#38bdf8,color:#f8fafc
    end

    3["<div style='font-weight: bold'>Downstream HTTP Services</div><div style='font-size: 70%; margin-top: 0px'>[Software System]</div><div style='font-size: 80%; margin-top:10px'>External domain microservices<br />(e.g., Ledger, SPI, Pix Core)<br />and webhook endpoints invoked<br />by saga steps and<br />compensations.</div>"]
    style 3 fill:#1e293b,stroke:#64748b,color:#e2e8f0

    46-. "<div>1. TimeoutSchedulerWorker<br />polls expired WAIT_ASYNC<br />executions</div><div style='font-size: 70%'>[JDBC / PostgreSQL]</div>" .->47
    46-. "<div>2. Invoke<br />ProcessTimeoutsUseCase</div><div style='font-size: 70%'>[In-process]</div>" .->9
    9-. "<div>3. Transition execution to<br />COMPENSATING & acquire<br />fencing token</div><div style='font-size: 70%'>[JDBC / PostgreSQL]</div>" .->47
    9-. "<div>4. Execute LIFO compensations<br />(reverse order of completed<br />steps)</div><div style='font-size: 70%'>[HTTPS / JSON]</div>" .->3
    9-. "<div>5. Record compensation<br />events, mark COMPENSATED, &<br />enqueue outbox event</div><div style='font-size: 70%'>[JDBC / PostgreSQL]</div>" .->47
    46-. "<div>6. OutboxPublisherWorker<br />claims outbox message</div><div style='font-size: 70%'>[JDBC / PostgreSQL]</div>" .->47
    46-. "<div>7. Deliver CloudEvents 1.0<br />webhook notification</div><div style='font-size: 70%'>[HTTPS / JSON]</div>" .->3

  end
```

## Deployment View — Kubernetes / Helm

```mermaid
graph LR
  linkStyle default fill:#ffffff

  subgraph diagram ["Deployment View: Netivot - Kubernetes"]
    style diagram fill:#ffffff,stroke:#ffffff

    subgraph 146 ["Kubernetes Cluster"]
      style 146 fill:#ffffff,stroke:#444444,color:#f8fafc

      subgraph 147 ["netivot-system Namespace"]
        style 147 fill:#ffffff,stroke:#444444,color:#f8fafc

        subgraph 148 ["Netivot Pod (HPA 2..10 / KEDA 2..20)"]
          style 148 fill:#ffffff,stroke:#444444,color:#f8fafc

          149("<div style='font-weight: bold'>netivot-server</div><div style='font-size: 70%; margin-top: 0px'>[Container: Kotlin 2.1, Ktor 3 (Netty), gRPC]</div><div style='font-size: 80%; margin-top:10px'>Clean Architecture saga<br />coordinator exposing REST<br />(OpenAPI 3.1), gRPC,<br />/health/*, and /metrics<br />endpoints.</div>")
          style 149 fill:#0f172a,stroke:#38bdf8,color:#f8fafc
          150["<div style='font-weight: bold'>Background Workers</div><div style='font-size: 70%; margin-top: 0px'>[Container: Kotlin Coroutines, Kafka Client]</div><div style='font-size: 80%; margin-top:10px'>In-process coroutine workers:<br />TimeoutSchedulerWorker,<br />ReaperWorker,<br />OutboxPublisherWorker,<br />RetentionWorker, and<br />KafkaIngressWorker.</div>"]
          style 150 fill:#1e293b,stroke:#f59e0b,color:#f8fafc
          152["<div style='font-weight: bold'>CNCF Admin Console</div><div style='font-size: 70%; margin-top: 0px'>[Container: HTML, Tailwind CSS, Mermaid.js]</div><div style='font-size: 80%; margin-top:10px'>Air-gap safe single-page<br />application served at /admin<br />with live Mermaid DAGs,<br />execution timelines, signals,<br />and time-travel reset.</div>"]
          style 152 fill:#1e293b,stroke:#818cf8,color:#f8fafc
        end

        subgraph 154 ["PostgreSQL 16"]
          style 154 fill:#ffffff,stroke:#444444,color:#f8fafc

          155[("<div style='font-weight: bold'>PostgreSQL 16</div><div style='font-size: 70%; margin-top: 0px'>[Container: PostgreSQL 16]</div><div style='font-size: 80%; margin-top:10px'>Relational store with Flyway<br />migrations (V1-V18) for<br />executions, workflow_events,<br />outbox, task_queue, signals,<br />human_tasks, tenants,<br />feature_flags, and<br />partitioned audit_log.</div>")]
          style 155 fill:#0f172a,stroke:#10b981,color:#f8fafc
        end

        subgraph 158 ["Kafka Cluster (Optional)"]
          style 158 fill:#ffffff,stroke:#444444,color:#f8fafc

          159["<div style='font-weight: bold'>Apache Kafka</div><div style='font-size: 70%; margin-top: 0px'>[Software System]</div><div style='font-size: 80%; margin-top:10px'>Optional event streaming<br />backbone for asynchronous<br />workflow ingress<br />(start/resume) and<br />CloudEvents outbox<br />publishing.</div>"]
          style 159 fill:#1e293b,stroke:#64748b,color:#e2e8f0
        end

        subgraph 161 ["Observability Stack"]
          style 161 fill:#ffffff,stroke:#444444,color:#f8fafc

          162["<div style='font-weight: bold'>Observability Stack</div><div style='font-size: 70%; margin-top: 0px'>[Software System]</div><div style='font-size: 80%; margin-top:10px'>Prometheus (scraping<br />/metrics), Grafana<br />dashboards, and OpenTelemetry<br />Collector (OTLP gRPC traces).</div>"]
          style 162 fill:#1e293b,stroke:#64748b,color:#e2e8f0
        end

        subgraph 165 ["OPA Sidecar / Service (Optional)"]
          style 165 fill:#ffffff,stroke:#444444,color:#f8fafc

          166["<div style='font-weight: bold'>OPA Policy Engine</div><div style='font-size: 70%; margin-top: 0px'>[Software System]</div><div style='font-size: 80%; margin-top:10px'>Optional Open Policy Agent<br />evaluating fine-grained<br />RBAC/ABAC policies for<br />sensitive Admin operations.</div>"]
          style 166 fill:#1e293b,stroke:#64748b,color:#e2e8f0
        end

      end

    end

    150-. "<div>Invokes ProcessTimeouts,<br />ProcessStuckExecutions,<br />StartWorkflow, and<br />ResumeAsyncWorkflow use cases</div><div style='font-size: 70%'>[In-process]</div>" .->149
    152-. "<div>Calls Admin, Studio,<br />ExecutionQuery, Tenant, and<br />Flag APIs</div><div style='font-size: 70%'>[HTTPS / JSON]</div>" .->149
    149-. "<div>Reads/writes executions,<br />events, outbox, definitions,<br />tenants, flags, tasks,<br />signals</div><div style='font-size: 70%'>[JDBC / PostgreSQL]</div>" .->155
    150-. "<div>Claims timeouts, stale<br />leases, outbox messages, and<br />purges retention data</div><div style='font-size: 70%'>[JDBC / PostgreSQL]</div>" .->155
    150-. "<div>Consumes<br />netivot.workflow.start/resume<br />and publishes to<br />netivot.saga.events</div><div style='font-size: 70%'>[Kafka Protocol]</div>" .->159
    162-. "<div>Scrapes /metrics</div><div style='font-size: 70%'>[HTTP]</div>" .->149
    149-. "<div>Exports OTLP traces</div><div style='font-size: 70%'>[OTLP gRPC]</div>" .->162
    149-. "<div>Evaluates Admin authorization<br />policies</div><div style='font-size: 70%'>[HTTP / JSON]</div>" .->166

  end
```

