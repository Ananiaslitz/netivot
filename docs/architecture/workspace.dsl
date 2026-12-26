workspace "Netivot" "C4 Architecture Model for Netivot — PostgreSQL-Native Declarative Saga Execution Coordinator" {

    model {
        !impliedRelationships false
        properties {
            "structurizr.groupSeparator" "/"
        }

        # =====================================================================
        # People / Actors
        # =====================================================================
        platformEngineer = person "Platform Engineer / SRE" "Authors YAML + CEL workflows, monitors sagas, manages tenants/flags, and triggers DLQ replays or time-travel resets." "Person"

        # =====================================================================
        # External Software Systems
        # =====================================================================
        clientApp = softwareSystem "Client Microservices" "Triggers workflows, polls execution status, and delivers async resume callbacks or task/signal completions." "External"
        downstreamServices = softwareSystem "Downstream HTTP Services" "External domain microservices (e.g., Ledger, SPI, Pix Core) and webhook endpoints invoked by saga steps and compensations." "External"
        kafka = softwareSystem "Apache Kafka" "Optional event streaming backbone for asynchronous workflow ingress (start/resume) and CloudEvents outbox publishing." "External,Optional"
        oidcIdp = softwareSystem "OIDC / JWKS Identity Provider" "External identity provider issuing RS256 JWTs and serving JWKS public keys for RBAC (SEC_VIEWER, SEC_EXECUTOR, SEC_ADMIN)." "External"
        observabilityStack = softwareSystem "Observability Stack" "Prometheus (scraping /metrics), Grafana dashboards, and OpenTelemetry Collector (OTLP gRPC traces)." "External"
        opaEngine = softwareSystem "OPA Policy Engine" "Optional Open Policy Agent evaluating fine-grained RBAC/ABAC policies for sensitive Admin operations." "External,Optional"

        # =====================================================================
        # Netivot Software System
        # =====================================================================
        netivot = softwareSystem "Netivot" "PostgreSQL-native declarative Saga Execution Coordinator (SEC) driven by YAML + CEL state machines with guaranteed LIFO compensation." {

            # -----------------------------------------------------------------
            # Containers
            # -----------------------------------------------------------------
            netivotServer = container "netivot-server" "Clean Architecture saga coordinator exposing REST (OpenAPI 3.1), gRPC, /health/*, and /metrics endpoints." "Kotlin 2.1, Ktor 3 (Netty), gRPC" "Server" {

                group "Interfaces" {
                    workflowRoutes = component "WorkflowRoutes" "REST endpoints for starting workflows (POST /v1/workflows/{name}/executions) and resuming async sagas (POST /v1/workflows/resume/{correlationId})." "Ktor Routing" "Interface"
                    adminRoutes = component "AdminRoutes" "Admin REST endpoints for stats, DLQ replay, outbox inspection, force compensation, and time-travel reset." "Ktor Routing" "Interface"
                    taskAndSignalRoutes = component "TaskAndSignalRoutes" "REST endpoints for external task queue polling/completion and workflow signal delivery." "Ktor Routing" "Interface"
                    humanTaskAndStudioRoutes = component "HumanTaskAndStudioRoutes" "REST endpoints for human-in-the-loop task approvals and Workflow Studio YAML validation/preview." "Ktor Routing" "Interface"
                    tenantRoutes = component "TenantRoutes" "REST endpoints for multi-tenant registration, status management, and STRICT/AUTO_PROVISION tenancy." "Ktor Routing" "Interface"
                    featureFlagRoutes = component "FeatureFlagRoutes" "REST endpoints for deterministic feature flags and canary workflow rollouts." "Ktor Routing" "Interface"
                    executionQueryRoutes = component "ExecutionQueryRoutes" "REST endpoints for querying execution snapshots, event timelines, and keyset-paginated lists." "Ktor Routing" "Interface"
                    docsRoutes = component "DocsRoutes" "Serves OpenAPI 3.1 (/docs, /openapi.yaml) and AsyncAPI (/asyncapi, /asyncapi.yaml) documentation." "Ktor Routing" "Interface"
                    grpcServer = component "NetivotGrpcServer" "Optional gRPC server for high-throughput start, resume, query, and task queue operations with JWT interceptor." "gRPC / Protobuf" "Interface"
                }

                group "Application" {
                    startWorkflowUseCase = component "StartWorkflowUseCase" "Validates tenant/flags, enforces idempotency, acquires concurrency semaphore, and starts execution via SagaEngine." "Kotlin UseCase" "Application"
                    resumeAsyncWorkflowUseCase = component "ResumeAsyncWorkflowUseCase" "Resolves execution by correlationId, applies optimistic locking, and resumes suspended async steps." "Kotlin UseCase" "Application"
                    adminOperationsUseCase = component "AdminOperationsUseCase" "Executes DLQ replay, manual force-compensation, and time-travel execution resets." "Kotlin UseCase" "Application"
                    tenantUseCase = component "TenantUseCase" "Manages tenant lifecycle, status validation, and auto-provisioning." "Kotlin UseCase" "Application"
                    featureFlagUseCase = component "FeatureFlagUseCase" "Evaluates deterministic rollout percentages and feature flag rules for workflow routing." "Kotlin UseCase" "Application"
                    processTimeoutsUseCase = component "ProcessTimeoutsUseCase" "Claims expired WAIT_ASYNC executions and triggers timeout transitions or LIFO compensation." "Kotlin UseCase" "Application"
                    processStuckExecutionsUseCase = component "ProcessStuckExecutionsUseCase" "Reclaims stale RUNNING executions whose lease/heartbeat expired via fencing tokens." "Kotlin UseCase" "Application"
                }

                group "Domain" {
                    sagaEngine = component "SagaEngine" "Pure domain state machine executing steps, evaluating CEL transitions, pausing on WAIT_ASYNC/human tasks, and recording events." "Pure Kotlin" "Domain"
                    compensationEngine = component "CompensationEngine" "Executes per-step compensations in strict LIFO order with idempotency and fencing tokens." "Pure Kotlin" "Domain"
                    graphValidator = component "GraphValidator" "Validates workflow DAGs for reachability, cycles, terminal states, and compensation references." "Pure Kotlin" "Domain"
                    conditionEvaluator = component "ConditionEvaluator" "Compiles and evaluates Google CEL expressions against execution context and step outputs." "dev.cel:cel" "Domain"
                    featureFlagEvaluator = component "FeatureFlagEvaluator" "Deterministic hashing and rule evaluation for canary rollouts and feature flags." "Pure Kotlin" "Domain"
                    inputSchemaValidator = component "InputSchemaValidator" "Validates workflow input payloads against declarative YAML schema constraints." "Pure Kotlin" "Domain"
                    mermaidRenderer = component "MermaidRenderer" "Renders declarative WorkflowDefinition state machines into Mermaid flowchart diagrams." "Pure Kotlin" "Domain"
                    jsonMerge = component "JsonMerge" "Deterministic deep JSON merge utility for accumulating step outputs into execution context." "Pure Kotlin" "Domain"
                    uuidV7 = component "UuidV7" "Time-ordered UUIDv7 generator for B-tree index locality on executions and events." "Pure Kotlin" "Domain"
                }

                group "Infrastructure" {
                    postgresExecutionRepo = component "PostgresExecutionRepository" "PostgreSQL repository for executions, event sourcing log, optimistic locking, and fencing tokens." "JDBC / HikariCP" "Infrastructure"
                    postgresOutboxRepo = component "PostgresOutboxRepository" "Transactional outbox repository with lease-based claiming, backoff, and DLQ support." "JDBC / HikariCP" "Infrastructure"
                    postgresOtherRepos = component "PostgresAuxiliaryRepositories" "Repositories for workflow definitions, tenants, feature flags, task queues, signals, human tasks, and partitioned audit logs." "JDBC / HikariCP" "Infrastructure"
                    ktorActionDispatcher = component "KtorActionDispatcher" "Dispatches outbound HTTP step and compensation calls with SSRF guard, W3C trace propagation, and exponential backoff." "Ktor Client CIO" "Infrastructure"
                    resilience4j = component "Resilience4j" "Per-host CircuitBreaker and Bulkhead isolation protecting downstream HTTP dispatches." "Resilience4j" "Infrastructure"
                    jwtVerifier = component "JwtVerifier" "Verifies HS256 or RS256 OIDC/JWKS JWTs and extracts tenantId and SecRole claims." "JWT / JWKS" "Infrastructure"
                    sensitiveDataProtector = component "SensitiveDataProtector" "Masks PII fields (MASK_FIELDS) in logs/events and encrypts payloads via AES-256-GCM key ring rotation." "AES-256-GCM" "Infrastructure"
                    micrometerMetrics = component "MicrometerSagaMetrics" "Publishes saga execution, step latency, compensation, and Resilience4j metrics to Prometheus." "Micrometer / Prometheus" "Infrastructure"
                    opaPolicyEvaluator = component "OpaPolicyEvaluator" "Calls external OPA Policy Engine to authorize privileged Admin operations." "Ktor Client / OPA" "Infrastructure"
                    yamlWorkflowLoader = component "YamlWorkflowLoader" "Loads and validates YAML workflow definitions from classpath and GitOps directories." "kaml / YAML" "Infrastructure"
                }
            }

            adminConsole = container "CNCF Admin Console" "Air-gap safe single-page application served at /admin with live Mermaid DAGs, execution timelines, signals, and time-travel reset." "HTML, Tailwind CSS, Mermaid.js" "WebApp"

            backgroundWorkers = container "Background Workers" "In-process coroutine workers: TimeoutSchedulerWorker, ReaperWorker, OutboxPublisherWorker, RetentionWorker, and KafkaIngressWorker." "Kotlin Coroutines, Kafka Client" "Worker"

            postgres = container "PostgreSQL 16" "Relational store with Flyway migrations (V1-V18) for executions, workflow_events, outbox, task_queue, signals, human_tasks, tenants, feature_flags, and partitioned audit_log." "PostgreSQL 16" "Database"

            netivotCli = container "netivot-cli" "Offline CLI for validating YAML workflows, rendering Mermaid DAGs, and evaluating CEL expressions." "Kotlin CLI" "CLI"

            netivotSdk = container "netivot-sdk & Polyglot SDKs" "Client libraries for Kotlin, Java 21, Go, TypeScript, and PHP 8.2+ with automatic Idempotency-Key and retry/backoff." "Kotlin, Java, Go, TS, PHP" "SDK"
        }

        # =====================================================================
        # Relationships — System Context Level
        # =====================================================================
        platformEngineer -> netivot "Monitors sagas, manages tenants/flags, validates YAML, and triggers resets/replays" "HTTPS / CLI"
        clientApp -> netivot "Starts and resumes sagas, polls status, completes tasks/signals" "REST / gRPC / SDK"
        netivot -> downstreamServices "Executes forward HTTP steps, LIFO compensations, and webhook outbox events" "HTTPS / JSON"
        netivot -> kafka "Consumes start/resume commands and publishes CloudEvents 1.0 outbox messages" "Kafka Protocol" "Optional"
        netivot -> oidcIdp "Fetches JWKS public keys to verify RS256 JWT tokens" "HTTPS / JWKS"
        observabilityStack -> netivot "Scrapes Prometheus metrics from /metrics" "HTTP"
        netivot -> observabilityStack "Exports distributed traces via OTLP gRPC" "OTLP gRPC"
        netivot -> opaEngine "Evaluates RBAC/ABAC policies for Admin operations" "HTTP / JSON" "Optional"

        # =====================================================================
        # Relationships — Container Level
        # =====================================================================
        platformEngineer -> adminConsole "Inspects DAGs, timelines, DLQ, and triggers resets" "HTTPS (/admin)"
        platformEngineer -> netivotCli "Validates YAML workflows, renders Mermaid, evaluates CEL offline" "CLI"
        clientApp -> netivotSdk "Uses typed client API with retries and idempotency" "In-process"
        clientApp -> netivotServer "Calls REST (/v1/*) or gRPC APIs directly" "HTTPS / gRPC"
        netivotSdk -> netivotServer "Invokes saga start, resume, query, and tenant endpoints" "HTTPS / JSON"
        adminConsole -> netivotServer "Calls Admin, Studio, ExecutionQuery, Tenant, and Flag APIs" "HTTPS / JSON"

        netivotServer -> postgres "Reads/writes executions, events, outbox, definitions, tenants, flags, tasks, signals" "JDBC / PostgreSQL"
        netivotServer -> downstreamServices "Dispatches HTTP step actions and LIFO compensations" "HTTPS / JSON"
        netivotServer -> oidcIdp "Fetches JWKS keys for JWT verification" "HTTPS / JWKS"
        netivotServer -> opaEngine "Evaluates Admin authorization policies" "HTTP / JSON"
        netivotServer -> observabilityStack "Exports OTLP traces" "OTLP gRPC"
        observabilityStack -> netivotServer "Scrapes /metrics" "HTTP"

        backgroundWorkers -> netivotServer "Invokes ProcessTimeouts, ProcessStuckExecutions, StartWorkflow, and ResumeAsyncWorkflow use cases" "In-process"
        backgroundWorkers -> postgres "Claims timeouts, stale leases, outbox messages, and purges retention data" "JDBC / PostgreSQL"
        backgroundWorkers -> kafka "Consumes netivot.workflow.start/resume and publishes to netivot.saga.events" "Kafka Protocol" "Optional"
        backgroundWorkers -> downstreamServices "Delivers CloudEvents 1.0 webhook outbox notifications" "HTTPS / JSON"

        # =====================================================================
        # Relationships — Component Level (inside netivot-server)
        # =====================================================================
        # External / Container -> Interfaces
        clientApp -> workflowRoutes "POST /v1/workflows/{name}/executions & /resume/{correlationId}" "HTTPS / JSON"
        clientApp -> executionQueryRoutes "GET /v1/executions/{id}" "HTTPS / JSON"
        clientApp -> taskAndSignalRoutes "Polls/completes tasks and sends signals" "HTTPS / JSON"
        clientApp -> grpcServer "StartWorkflow / ResumeWorkflow / GetExecution" "gRPC"
        netivotSdk -> workflowRoutes "Starts and resumes sagas" "HTTPS / JSON"
        netivotSdk -> executionQueryRoutes "Queries execution state" "HTTPS / JSON"
        adminConsole -> adminRoutes "Stats, DLQ replay, force-compensate, time-travel reset" "HTTPS / JSON"
        adminConsole -> humanTaskAndStudioRoutes "Human task approvals & Studio YAML preview" "HTTPS / JSON"
        adminConsole -> tenantRoutes "Manages tenants" "HTTPS / JSON"
        adminConsole -> featureFlagRoutes "Manages feature flags" "HTTPS / JSON"
        adminConsole -> executionQueryRoutes "Queries executions & event timelines" "HTTPS / JSON"
        platformEngineer -> docsRoutes "Views OpenAPI (/docs) & AsyncAPI (/asyncapi)" "HTTPS"

        # Security & Metrics cross-cutting
        workflowRoutes -> jwtVerifier "Authenticates & extracts AuthPrincipal"
        adminRoutes -> jwtVerifier "Authenticates SEC_ADMIN role"
        adminRoutes -> opaPolicyEvaluator "Authorizes sensitive admin actions"
        opaPolicyEvaluator -> opaEngine "POST /v1/data/netivot/authz" "HTTP / JSON"
        jwtVerifier -> oidcIdp "Fetches JWKS" "HTTPS"

        # Interfaces -> Application
        workflowRoutes -> startWorkflowUseCase "Delegates start"
        workflowRoutes -> resumeAsyncWorkflowUseCase "Delegates async resume"
        grpcServer -> startWorkflowUseCase "Delegates gRPC start"
        grpcServer -> resumeAsyncWorkflowUseCase "Delegates gRPC resume"
        adminRoutes -> adminOperationsUseCase "Delegates replay, compensate, reset"
        taskAndSignalRoutes -> resumeAsyncWorkflowUseCase "Resumes on task/signal completion"
        humanTaskAndStudioRoutes -> resumeAsyncWorkflowUseCase "Resumes on human approval"
        humanTaskAndStudioRoutes -> yamlWorkflowLoader "Validates Studio YAML"
        tenantRoutes -> tenantUseCase "Delegates tenant operations"
        featureFlagRoutes -> featureFlagUseCase "Delegates flag operations"

        # Workers -> Application
        backgroundWorkers -> processTimeoutsUseCase "Polls expired WAIT_ASYNC timeouts"
        backgroundWorkers -> processStuckExecutionsUseCase "Reclaims stale RUNNING executions"
        backgroundWorkers -> startWorkflowUseCase "Starts Kafka-ingested workflows"
        backgroundWorkers -> resumeAsyncWorkflowUseCase "Resumes Kafka-ingested callbacks"

        # Application -> Domain & Infrastructure
        startWorkflowUseCase -> tenantUseCase "Validates ACTIVE tenant"
        startWorkflowUseCase -> featureFlagUseCase "Resolves workflow version/flag"
        startWorkflowUseCase -> sagaEngine "Starts saga execution"
        startWorkflowUseCase -> postgresExecutionRepo "Checks idempotency & persists state"
        startWorkflowUseCase -> micrometerMetrics "Records start metrics"

        resumeAsyncWorkflowUseCase -> tenantUseCase "Validates tenant"
        resumeAsyncWorkflowUseCase -> sagaEngine "Resumes suspended execution"
        resumeAsyncWorkflowUseCase -> postgresExecutionRepo "Loads & saves with optimistic lock"

        processTimeoutsUseCase -> sagaEngine "Triggers timeout transition or compensation"
        processTimeoutsUseCase -> postgresExecutionRepo "Claims expired executions"

        processStuckExecutionsUseCase -> sagaEngine "Reclaims and advances/compensates stuck sagas"
        processStuckExecutionsUseCase -> postgresExecutionRepo "Acquires fencing token lease"

        adminOperationsUseCase -> sagaEngine "Triggers time-travel reset"
        adminOperationsUseCase -> compensationEngine "Triggers force-compensation"
        adminOperationsUseCase -> postgresOutboxRepo "Replays DLQ outbox messages"

        featureFlagUseCase -> featureFlagEvaluator "Evaluates deterministic rollout rules"
        featureFlagUseCase -> conditionEvaluator "Evaluates CEL targeting rules"
        featureFlagUseCase -> postgresOtherRepos "Reads/writes feature flags"
        tenantUseCase -> postgresOtherRepos "Reads/writes tenants"

        # Domain interactions
        sagaEngine -> conditionEvaluator "Evaluates CEL transition & branching expressions"
        sagaEngine -> inputSchemaValidator "Validates input payload schema"
        sagaEngine -> compensationEngine "Triggers LIFO rollback on failure/timeout"
        sagaEngine -> jsonMerge "Merges step outputs into context"
        sagaEngine -> uuidV7 "Generates time-ordered IDs"
        sagaEngine -> ktorActionDispatcher "Dispatches forward HTTP step actions"
        sagaEngine -> postgresExecutionRepo "Persists execution & execution_events"
        sagaEngine -> micrometerMetrics "Records step & saga duration metrics"

        compensationEngine -> ktorActionDispatcher "Dispatches LIFO compensation HTTP actions"
        compensationEngine -> postgresExecutionRepo "Records compensation events"
        compensationEngine -> micrometerMetrics "Records compensation metrics"

        yamlWorkflowLoader -> graphValidator "Validates DAG & reachability"
        graphValidator -> conditionEvaluator "Syntax-checks CEL expressions"
        humanTaskAndStudioRoutes -> mermaidRenderer "Renders Mermaid DAG"

        # Infrastructure -> External / DB
        postgresExecutionRepo -> sensitiveDataProtector "Masks PII & encrypts AES-256-GCM payloads"
        postgresOutboxRepo -> sensitiveDataProtector "Encrypts/decrypts outbox payloads"
        postgresExecutionRepo -> postgres "Reads/writes executions & workflow_events" "JDBC"
        postgresOutboxRepo -> postgres "Reads/writes transactional outbox" "JDBC"
        postgresOtherRepos -> postgres "Reads/writes definitions, tenants, flags, tasks, signals, audit_log" "JDBC"
        ktorActionDispatcher -> resilience4j "Executes within CircuitBreaker & Bulkhead"
        resilience4j -> downstreamServices "Forwards HTTP calls with W3C traceparent" "HTTPS / JSON"
        micrometerMetrics -> observabilityStack "Exposes Prometheus /metrics & OTLP spans" "HTTP / OTLP"

        # =====================================================================
        # Deployment Environment — Kubernetes / Helm (charts/netivot/values.yaml)
        # =====================================================================
        deploymentEnvironment "Kubernetes" {
            deploymentNode "Kubernetes Cluster" "Multi-AZ cluster with TopologySpreadConstraints & NetworkPolicy" "Kubernetes" {
                deploymentNode "netivot-system Namespace" "Scoped by NetworkPolicy (PG :5432, Kafka :9092, OTel :4317)" "Kubernetes Namespace" {

                    deploymentNode "Netivot Pod (HPA 2..10 / KEDA 2..20)" "Non-root (UID 1000), readOnlyRootFilesystem, ClusterIP :8080, optional SPIFFE CSI" "Kubernetes Deployment" {
                        serverInstance = containerInstance netivotServer
                        workersInstance = containerInstance backgroundWorkers
                        consoleInstance = containerInstance adminConsole
                    }

                    deploymentNode "PostgreSQL 16" "Managed HA PostgreSQL or StatefulSet (:5432)" "PostgreSQL 16" {
                        dbInstance = containerInstance postgres
                    }

                    deploymentNode "Kafka Cluster (Optional)" "KEDA lag-based autoscaling on netivot.workflow.start/resume (:9092)" "Apache Kafka" {
                        kafkaInstance = softwareSystemInstance kafka
                    }

                    deploymentNode "Observability Stack" "ServiceMonitor (:8080/metrics, 15s) & OTel Collector (:4317)" "Prometheus / Grafana / OTel" {
                        obsInstance = softwareSystemInstance observabilityStack
                    }

                    deploymentNode "OPA Sidecar / Service (Optional)" "Policy evaluation endpoint for Admin routes" "Open Policy Agent" {
                        opaInstance = softwareSystemInstance opaEngine
                    }
                }
            }
        }
    }

    views {
        # 1. System Context View
        systemContext netivot "SystemContext" "Netivot Saga Execution Coordinator — System Context" {
            include *
            autoLayout lr
        }

        # 2. Container View
        container netivot "Containers" "Netivot — Container Architecture" {
            include *
            autoLayout lr
        }

        # 3. Component View (netivot-server)
        component netivotServer "Components" "netivot-server — Clean Architecture Components" {
            include *
            autoLayout lr 300 120
        }

        # 4. Dynamic View 1: Async Saga Happy Path (start -> 202 -> resume -> 200)
        dynamic netivot "AsyncSagaHappyPath" "Async Saga Happy Path: start -> 202 Accepted -> resume -> 200 OK" {
            clientApp -> netivotServer "POST /v1/workflows/pix-cashout/executions (Idempotency-Key, X-Correlation-Id)"
            netivotServer -> postgres "Persist execution (RUNNING) & VALIDATE_ACCOUNT / HOLD_FUNDS events"
            netivotServer -> downstreamServices "Execute synchronous steps (VALIDATE_ACCOUNT -> HOLD_FUNDS)"
            netivotServer -> downstreamServices "Dispatch async step (DISPATCH_SPI)"
            netivotServer -> postgres "Suspend at WAIT_ASYNC (HTTP 202 Accepted returned to client)"
            clientApp -> netivotServer "POST /v1/workflows/resume/{correlationId} (SPI_CONFIRMED)"
            netivotServer -> postgres "Optimistic lock & resume execution"
            netivotServer -> downstreamServices "Execute SETTLE_LEDGER"
            netivotServer -> postgres "Mark COMPLETED_END & enqueue outbox event (HTTP 200 OK)"
            backgroundWorkers -> postgres "Claim & mark outbox message published"
            backgroundWorkers -> kafka "Publish CloudEvents 1.0 completion event"
            autoLayout lr
        }

        # 5. Dynamic View 2: Timeout & LIFO Compensation
        dynamic netivot "TimeoutAndLifoCompensation" "Timeout Detection & Guaranteed LIFO Compensation" {
            backgroundWorkers -> postgres "TimeoutSchedulerWorker polls expired WAIT_ASYNC executions"
            backgroundWorkers -> netivotServer "Invoke ProcessTimeoutsUseCase"
            netivotServer -> postgres "Transition execution to COMPENSATING & acquire fencing token"
            netivotServer -> downstreamServices "Execute LIFO compensations (reverse order of completed steps)"
            netivotServer -> postgres "Record compensation events, mark COMPENSATED, & enqueue outbox event"
            backgroundWorkers -> postgres "OutboxPublisherWorker claims outbox message"
            backgroundWorkers -> downstreamServices "Deliver CloudEvents 1.0 webhook notification"
            autoLayout lr
        }

        # 6. Deployment View (Kubernetes / Helm)
        deployment netivot "Kubernetes" "KubernetesDeployment" "Netivot — Kubernetes / Helm Production Deployment" {
            include *
            autoLayout lr
        }

        # =====================================================================
        # Styles — CNCF Dark / Slate Palette
        # =====================================================================
        styles {
            element "Element" {
                color #f8fafc
                fontSize 22
            }
            element "Person" {
                shape Person
                background #1e293b
                stroke #38bdf8
                strokeWidth 3
                color #f8fafc
            }
            element "Software System" {
                background #0f172a
                stroke #38bdf8
                strokeWidth 2
                color #f8fafc
            }
            element "External" {
                background #1e293b
                stroke #64748b
                strokeWidth 2
                color #e2e8f0
            }
            element "Optional" {
                border dashed
                opacity 85
            }
            element "Server" {
                shape RoundedBox
                background #0f172a
                stroke #38bdf8
                strokeWidth 3
            }
            element "WebApp" {
                shape WebBrowser
                background #1e293b
                stroke #818cf8
                strokeWidth 2
            }
            element "Worker" {
                shape Hexagon
                background #1e293b
                stroke #f59e0b
                strokeWidth 2
            }
            element "Database" {
                shape Cylinder
                background #0f172a
                stroke #10b981
                strokeWidth 3
            }
            element "CLI" {
                shape RoundedBox
                background #334155
                stroke #94a3b8
            }
            element "SDK" {
                shape Component
                background #1e293b
                stroke #38bdf8
            }
            element "Interface" {
                shape RoundedBox
                background #0c4a6e
                stroke #38bdf8
            }
            element "Application" {
                shape RoundedBox
                background #312e81
                stroke #818cf8
            }
            element "Domain" {
                shape RoundedBox
                background #064e3b
                stroke #10b981
            }
            element "Infrastructure" {
                shape RoundedBox
                background #451a03
                stroke #f59e0b
            }
            relationship "Relationship" {
                color #94a3b8
                thickness 2
                fontSize 18
                routing Curved
            }
            relationship "Optional" {
                style dashed
                color #64748b
            }
        }
    }
}
