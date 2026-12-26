package com.sec

import com.sec.application.usecase.AdminOperationsUseCase
import com.sec.application.usecase.FeatureFlagUseCase
import com.sec.application.usecase.ProcessStuckExecutionsUseCase
import com.sec.application.usecase.ProcessTimeoutsUseCase
import com.sec.application.usecase.ResumeAsyncWorkflowUseCase
import com.sec.application.usecase.StartWorkflowUseCase
import com.sec.application.usecase.TenantUseCase
import com.sec.domain.engine.CompensationEngine
import com.sec.domain.engine.ConditionEvaluator
import com.sec.domain.engine.GraphValidator
import com.sec.domain.engine.SagaEngine
import com.sec.domain.model.TenancyMode
import com.sec.domain.port.ActionDispatcherPort
import com.sec.domain.port.OutboxDispatcherPort
import com.sec.infrastructure.http.KtorActionDispatcher
import com.sec.infrastructure.http.WebhookOutboxDispatcher
import com.sec.infrastructure.kafka.CompositeOutboxDispatcher
import com.sec.infrastructure.kafka.KafkaIngressConfig
import com.sec.infrastructure.kafka.KafkaIngressWorker
import com.sec.infrastructure.kafka.KafkaOutboxDispatcher
import com.sec.infrastructure.metrics.MicrometerSagaMetrics
import com.sec.infrastructure.persistence.DatabaseConfig
import com.sec.infrastructure.persistence.FlywayConfig
import com.sec.infrastructure.persistence.PostgresDefinitionRepository
import com.sec.infrastructure.persistence.PostgresExecutionRepository
import com.sec.infrastructure.persistence.PostgresFeatureFlagRepository
import com.sec.infrastructure.persistence.PostgresOutboxRepository
import com.sec.infrastructure.persistence.PostgresTenantRepository
import com.sec.infrastructure.security.AuthConfig
import com.sec.infrastructure.security.SensitiveDataProtector
import com.sec.infrastructure.security.configureJwtAuth
import com.sec.infrastructure.worker.OutboxPublisherWorker
import com.sec.infrastructure.worker.ReaperWorker
import com.sec.infrastructure.worker.RetentionWorker
import com.sec.infrastructure.worker.TimeoutSchedulerWorker
import com.sec.infrastructure.yaml.YamlWorkflowLoader
import com.sec.interfaces.rest.adminRoutes
import com.sec.interfaces.rest.configureGlobalErrorHandling
import com.sec.interfaces.rest.docsRoutes
import com.sec.interfaces.rest.executionQueryRoutes
import com.sec.interfaces.rest.featureFlagRoutes
import com.sec.interfaces.rest.humanTaskAndStudioRoutes
import com.sec.interfaces.rest.taskAndSignalRoutes
import com.sec.interfaces.rest.tenantRoutes
import com.sec.interfaces.rest.workflowRoutes
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationStarted
import io.ktor.server.application.ApplicationStopping
import io.ktor.server.application.install
import io.ktor.server.engine.embeddedServer
import io.ktor.server.metrics.micrometer.MicrometerMetrics
import io.ktor.server.netty.Netty
import io.ktor.server.plugins.calllogging.CallLogging
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.request.header
import io.ktor.server.request.path
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import io.micrometer.prometheusmetrics.PrometheusConfig
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry
import io.opentelemetry.api.GlobalOpenTelemetry
import io.opentelemetry.api.common.AttributeKey
import io.opentelemetry.api.common.Attributes
import io.opentelemetry.api.trace.propagation.W3CTraceContextPropagator
import io.opentelemetry.context.propagation.ContextPropagators
import io.opentelemetry.exporter.otlp.trace.OtlpGrpcSpanExporter
import io.opentelemetry.sdk.OpenTelemetrySdk
import io.opentelemetry.sdk.resources.Resource
import io.opentelemetry.sdk.trace.SdkTracerProvider
import io.opentelemetry.sdk.trace.export.BatchSpanProcessor
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import kotlinx.serialization.json.Json
import org.slf4j.event.Level
import javax.sql.DataSource

data class AppSettings(
    val dbConfig: DatabaseConfig = DatabaseConfig(
        jdbcUrl = System.getenv("DB_URL") ?: "jdbc:postgresql://localhost:5432/netivot",
        username = System.getenv("DB_USER") ?: "sec_user",
        password = System.getenv("DB_PASSWORD") ?: "sec_password"
    ),
    val timeoutPollIntervalMs: Long = System.getenv("TIMEOUT_POLL_INTERVAL_MS")?.toLongOrNull() ?: 500L,
    val reaperPollIntervalMs: Long = System.getenv("REAPER_POLL_INTERVAL_MS")?.toLongOrNull() ?: 5_000L,
    val reaperStaleThresholdMs: Long = System.getenv("REAPER_STALE_THRESHOLD_MS")?.toLongOrNull() ?: 60_000L,
    val outboxPollIntervalMs: Long = System.getenv("OUTBOX_POLL_INTERVAL_MS")?.toLongOrNull() ?: 500L,
    val retentionDays: Int = System.getenv("RETENTION_DAYS")?.toIntOrNull() ?: 90,
    val maxConcurrentExecutions: Int = System.getenv("MAX_CONCURRENT_EXECUTIONS")?.toIntOrNull() ?: 24,
    val authConfig: AuthConfig = AuthConfig(),
    val dataProtector: SensitiveDataProtector = SensitiveDataProtector.fromEnv(),
    val envOverrides: Map<String, String> = emptyMap(),
    val startTimeoutWorker: Boolean = true,
    val startReaperWorker: Boolean = true,
    val startOutboxWorker: Boolean = System.getenv("START_OUTBOX_WORKER")?.toBooleanStrictOrNull() ?: false,
    val startRetentionWorker: Boolean = System.getenv("START_RETENTION_WORKER")?.toBooleanStrictOrNull() ?: false,
    val tenancyMode: TenancyMode = System.getenv("TENANCY_MODE")?.let { raw ->
        runCatching { TenancyMode.valueOf(raw.uppercase()) }.getOrNull()
    } ?: TenancyMode.STRICT,
    val kafkaBootstrapServers: String? = System.getenv("KAFKA_BOOTSTRAP_SERVERS")?.takeIf { it.isNotBlank() },
    val kafkaOutboxTopic: String = System.getenv("KAFKA_OUTBOX_TOPIC")?.takeIf { it.isNotBlank() } ?: "netivot.saga.events",
    val kafkaIngressEnabled: Boolean = System.getenv("KAFKA_INGRESS_ENABLED")?.toBooleanStrictOrNull() ?: (System.getenv("KAFKA_BOOTSTRAP_SERVERS")?.isNotBlank() == true),
    val kafkaIngressConfig: KafkaIngressConfig? = null,
    val workflowsDir: String? = System.getenv("WORKFLOWS_DIR")?.takeIf { it.isNotBlank() },
    val opaUrl: String? = System.getenv("OPA_URL")?.takeIf { it.isNotBlank() },
    val grpcPort: Int = System.getenv("GRPC_PORT")?.toIntOrNull() ?: 0
)

fun main() {
    val port = System.getenv("PORT")?.toIntOrNull() ?: 8080
    embeddedServer(Netty, port = port, host = "0.0.0.0") {
        secModule(AppSettings())
    }.start(wait = true)
}

fun Application.secModule(
    settings: AppSettings = AppSettings(),
    customDataSource: DataSource? = null,
    customActionDispatcher: ActionDispatcherPort? = null,
    customOutboxDispatcher: OutboxDispatcherPort? = null
) {
    val otelSdk = initOpenTelemetry()

    val appJson = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    val prometheusRegistry = PrometheusMeterRegistry(PrometheusConfig.DEFAULT).apply {
        io.micrometer.core.instrument.binder.jvm.ClassLoaderMetrics().bindTo(this)
        io.micrometer.core.instrument.binder.jvm.JvmMemoryMetrics().bindTo(this)
        io.micrometer.core.instrument.binder.jvm.JvmGcMetrics().bindTo(this)
        io.micrometer.core.instrument.binder.jvm.JvmThreadMetrics().bindTo(this)
    }
    val sagaMetrics = MicrometerSagaMetrics(prometheusRegistry)

    install(ContentNegotiation) {
        json(appJson)
    }
    install(CallLogging) {
        level = Level.INFO
        mdc("traceId") { call ->
            call.request.header("X-Trace-Id") ?: call.request.header("traceparent") ?: "none"
        }
    }
    install(MicrometerMetrics) {
        registry = prometheusRegistry
    }
    configureGlobalErrorHandling()
    intercept(io.ktor.server.application.ApplicationCallPipeline.Monitoring) {
        val propagator = GlobalOpenTelemetry.getPropagators().textMapPropagator
        val extracted = propagator.extract(
            io.opentelemetry.context.Context.root(),
            context.request,
            object : io.opentelemetry.context.propagation.TextMapGetter<io.ktor.server.request.ApplicationRequest> {
                override fun keys(carrier: io.ktor.server.request.ApplicationRequest): Iterable<String> = carrier.headers.names()
                override fun get(carrier: io.ktor.server.request.ApplicationRequest?, key: String): String? = carrier?.headers?.get(key)
            }
        )
        val tracer = GlobalOpenTelemetry.getTracer("netivot-http")
        val span = tracer.spanBuilder("${context.request.local.method.value} ${context.request.path()}")
            .setParent(extracted)
            .setSpanKind(io.opentelemetry.api.trace.SpanKind.SERVER)
            .startSpan()
        val otelScope = span.makeCurrent()
        val traceId = span.spanContext.traceId
        if (span.spanContext.isValid) {
            org.slf4j.MDC.put("traceId", traceId)
        }
        try {
            proceed()
        } catch (t: Throwable) {
            span.recordException(t)
            span.setStatus(io.opentelemetry.api.trace.StatusCode.ERROR, t.message ?: "HTTP error")
            throw t
        } finally {
            otelScope.close()
            span.end()
            org.slf4j.MDC.remove("traceId")
        }
    }
    configureJwtAuth(settings.authConfig)

    val dataSource = customDataSource ?: FlywayConfig.createDataSource(settings.dbConfig, prometheusRegistry)
    FlywayConfig.migrate(dataSource)

    val definitionRepository = PostgresDefinitionRepository(dataSource)
    val executionRepository = PostgresExecutionRepository(dataSource, appJson, settings.dataProtector)
    val outboxRepository = PostgresOutboxRepository(dataSource, appJson, settings.dataProtector)
    val tenantRepository = PostgresTenantRepository(dataSource, appJson)
    val featureFlagRepository = PostgresFeatureFlagRepository(dataSource, appJson)
    val taskQueueRepository = com.sec.infrastructure.persistence.PostgresTaskQueueRepository(dataSource, appJson, settings.dataProtector)
    val signalRepository = com.sec.infrastructure.persistence.PostgresSignalRepository(dataSource, appJson, settings.dataProtector)
    val humanTaskRepository = com.sec.infrastructure.persistence.PostgresHumanTaskRepository(dataSource, appJson)
    val auditLogRepository = com.sec.infrastructure.persistence.PostgresAuditLogRepository(dataSource, appJson)
    runBlocking { runCatching { auditLogRepository.ensureNextMonthlyPartition() } }
    val tenantRateLimiter = com.sec.infrastructure.security.TenantRateLimiter(meterRegistry = prometheusRegistry)

    val conditionEvaluator = ConditionEvaluator()
    val graphValidator = GraphValidator(conditionEvaluator)
    val yamlLoader = YamlWorkflowLoader(
        graphValidator = graphValidator,
        envLookup = { key -> settings.envOverrides[key] ?: System.getenv(key) }
    )

    // Load historical versions from DB first, then load/verify bundled workflows + GitOps directory
    val definitions = yamlLoader.loadFromClasspath("workflows")
    val dirDefinitions = settings.workflowsDir?.let { yamlLoader.loadFromDirectory(it) }.orEmpty()
    runBlocking {
        definitionRepository.loadPersistedVersions { raw -> yamlLoader.parseAndValidate(raw) }
        definitions.forEach { definitionRepository.upsertAndVerify(it) }
        dirDefinitions.forEach { definitionRepository.upsertAndVerify(it) }
    }

    val sharedHttpClient = KtorActionDispatcher.defaultHttpClient()
    val actionDispatcher = customActionDispatcher ?: KtorActionDispatcher(httpClient = sharedHttpClient, json = appJson, meterRegistry = prometheusRegistry)
    val outboxDispatcher = customOutboxDispatcher ?: run {
        val dispatchers = buildList<com.sec.domain.port.OutboxDispatcherPort> {
            add(WebhookOutboxDispatcher(httpClient = sharedHttpClient, json = appJson))
            if (settings.kafkaBootstrapServers != null) {
                add(KafkaOutboxDispatcher(settings.kafkaBootstrapServers, settings.kafkaOutboxTopic, appJson))
            }
        }
        if (dispatchers.size == 1) dispatchers.first() else CompositeOutboxDispatcher(dispatchers)
    }

    val compensationEngine = CompensationEngine(executionRepository, actionDispatcher, sagaMetrics)
    val sagaEngine = SagaEngine(
        executionRepository,
        actionDispatcher,
        conditionEvaluator,
        compensationEngine,
        sagaMetrics,
        taskQueueRepository = taskQueueRepository,
        definitionRepository = definitionRepository,
        humanTaskRepository = humanTaskRepository,
        signalRepository = signalRepository
    )

    val tenantUseCase = TenantUseCase(tenantRepository, settings.tenancyMode)
    val featureFlagUseCase = FeatureFlagUseCase(featureFlagRepository, featureFlagRepository, definitionRepository, conditionEvaluator)
    val openFeatureProvider = com.sec.infrastructure.flags.NetivotOpenFeatureProvider(featureFlagUseCase)
    runCatching { dev.openfeature.sdk.OpenFeatureAPI.getInstance().setProvider(openFeatureProvider) }
    val startSemaphore = Semaphore(settings.maxConcurrentExecutions)
    val resumeSemaphore = Semaphore(settings.maxConcurrentExecutions)
    val startWorkflowUseCase = StartWorkflowUseCase(definitionRepository, executionRepository, sagaEngine, startSemaphore, sagaMetrics, tenantUseCase, featureFlagUseCase)
    val resumeAsyncWorkflowUseCase = ResumeAsyncWorkflowUseCase(definitionRepository, executionRepository, sagaEngine, resumeSemaphore, tenantUseCase)
    val processTimeoutsUseCase = ProcessTimeoutsUseCase(definitionRepository, executionRepository, sagaEngine)
    val processStuckExecutionsUseCase = ProcessStuckExecutionsUseCase(definitionRepository, executionRepository, sagaEngine)
    val adminOperationsUseCase = AdminOperationsUseCase(definitionRepository, executionRepository, sagaEngine, compensationEngine, outboxRepository)

    val timeoutWorker = TimeoutSchedulerWorker(processTimeoutsUseCase, settings.timeoutPollIntervalMs)
    val reaperWorker = ReaperWorker(processStuckExecutionsUseCase, settings.reaperPollIntervalMs, settings.reaperStaleThresholdMs)
    val outboxWorker = OutboxPublisherWorker(outboxRepository, outboxDispatcher, settings.outboxPollIntervalMs)
    val retentionWorker = RetentionWorker(executionRepository, settings.retentionDays, outboxRepository = outboxRepository, auditLogRepository = auditLogRepository)
    val kafkaIngressWorker = if (settings.kafkaIngressEnabled && (settings.kafkaIngressConfig != null || settings.kafkaBootstrapServers != null)) {
        val cfg = settings.kafkaIngressConfig ?: KafkaIngressConfig(bootstrapServers = settings.kafkaBootstrapServers!!)
        KafkaIngressWorker(cfg, startWorkflowUseCase, resumeAsyncWorkflowUseCase, startSemaphore, appJson, resumeSemaphore = resumeSemaphore)
    } else null
    val gitOpsWatcher = settings.workflowsDir?.let {
        com.sec.infrastructure.yaml.GitOpsWorkflowWatcher(it, yamlLoader, definitionRepository)
    }
    val policyEvaluator: com.sec.domain.port.PolicyEvaluatorPort = settings.opaUrl?.let {
        com.sec.infrastructure.security.OpaPolicyEvaluator(it, httpClient = sharedHttpClient, json = appJson)
    } ?: com.sec.domain.port.AllowAllPolicyEvaluator
    val grpcServer = if (settings.grpcPort > 0) {
        com.sec.interfaces.grpc.NetivotGrpcServer(
            settings.grpcPort,
            com.sec.interfaces.grpc.NetivotGrpcService(startWorkflowUseCase, resumeAsyncWorkflowUseCase, executionRepository, appJson, taskQueueRepository = taskQueueRepository),
            settings.authConfig
        )
    } else null

    if (settings.startTimeoutWorker) monitor.subscribe(ApplicationStarted) { timeoutWorker.start() }
    if (settings.startReaperWorker) monitor.subscribe(ApplicationStarted) { reaperWorker.start() }
    if (settings.startOutboxWorker) monitor.subscribe(ApplicationStarted) { outboxWorker.start() }
    if (settings.startRetentionWorker) monitor.subscribe(ApplicationStarted) { retentionWorker.start() }
    if (kafkaIngressWorker != null) monitor.subscribe(ApplicationStarted) { kafkaIngressWorker.start() }
    if (gitOpsWatcher != null) monitor.subscribe(ApplicationStarted) { gitOpsWatcher.start() }
    if (grpcServer != null) monitor.subscribe(ApplicationStarted) { grpcServer.start() }

    monitor.subscribe(ApplicationStopping) {
        runBlocking {
            kotlinx.coroutines.withTimeoutOrNull(10_000L) {
                kotlinx.coroutines.coroutineScope {
                    val stopScope = this
                    stopScope.launch(kotlinx.coroutines.Dispatchers.IO) { timeoutWorker.stop() }
                    stopScope.launch(kotlinx.coroutines.Dispatchers.IO) { reaperWorker.stop() }
                    stopScope.launch(kotlinx.coroutines.Dispatchers.IO) { outboxWorker.stop() }
                    stopScope.launch(kotlinx.coroutines.Dispatchers.IO) { retentionWorker.stop() }
                    stopScope.launch(kotlinx.coroutines.Dispatchers.IO) { kafkaIngressWorker?.stop() }
                    stopScope.launch(kotlinx.coroutines.Dispatchers.IO) { gitOpsWatcher?.stop() }
                    stopScope.launch(kotlinx.coroutines.Dispatchers.IO) { grpcServer?.stop() }
                }
            }
        }
        if (outboxDispatcher is AutoCloseable) runCatching { outboxDispatcher.close() }
        runCatching { openFeatureProvider.close() }
        runCatching { sharedHttpClient.close() }
        runCatching { otelSdk?.shutdown() }
        if (customDataSource == null && dataSource is AutoCloseable) runCatching { dataSource.close() }
    }

    routing {
        get("/health/live") {
            call.respondText("OK", status = HttpStatusCode.OK)
        }
        get("/health/ready") {
            val dbOk = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching {
                    dataSource.connection.use { conn ->
                        conn.createStatement().use { st ->
                            st.executeQuery("SELECT 1").use { rs -> rs.next() }
                        }
                    }
                }.getOrDefault(false)
            }
            if (dbOk) {
                call.respondText("OK", status = HttpStatusCode.OK)
            } else {
                call.respondText("DB_UNAVAILABLE", status = HttpStatusCode.ServiceUnavailable)
            }
        }
        get("/health") {
            val dbOk = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching {
                    dataSource.connection.use { conn ->
                        conn.createStatement().use { st ->
                            st.executeQuery("SELECT 1").use { rs -> rs.next() }
                        }
                    }
                }.getOrDefault(false)
            }
            if (dbOk) {
                call.respondText("OK", status = HttpStatusCode.OK)
            } else {
                call.respondText("DB_UNAVAILABLE", status = HttpStatusCode.ServiceUnavailable)
            }
        }
        get("/metrics") {
            call.respondText(prometheusRegistry.scrape())
        }
        get("/v1/auth/me") {
            val principal = call.attributes.getOrNull(com.sec.infrastructure.security.AuthPrincipalKey)
            if (!settings.authConfig.enabled) {
                call.respond(
                    HttpStatusCode.OK,
                    kotlinx.serialization.json.buildJsonObject {
                        put("auth_enabled", kotlinx.serialization.json.JsonPrimitive(false))
                        put("authenticated", kotlinx.serialization.json.JsonPrimitive(false))
                        put("subject", kotlinx.serialization.json.JsonPrimitive("anonymous"))
                        put("tenant_id", kotlinx.serialization.json.JsonPrimitive("default"))
                        put(
                            "roles",
                            kotlinx.serialization.json.JsonArray(
                                listOf("SEC_ADMIN", "SEC_EXECUTOR", "SEC_VIEWER").map {
                                    kotlinx.serialization.json.JsonPrimitive(it)
                                }
                            )
                        )
                    }
                )
            } else if (principal != null) {
                call.respond(
                    HttpStatusCode.OK,
                    kotlinx.serialization.json.buildJsonObject {
                        put("auth_enabled", kotlinx.serialization.json.JsonPrimitive(true))
                        put("authenticated", kotlinx.serialization.json.JsonPrimitive(true))
                        put("subject", kotlinx.serialization.json.JsonPrimitive(principal.subject))
                        put("tenant_id", kotlinx.serialization.json.JsonPrimitive(principal.tenantId))
                        put(
                            "roles",
                            kotlinx.serialization.json.JsonArray(
                                principal.roles.map { kotlinx.serialization.json.JsonPrimitive(it.name) }
                            )
                        )
                    }
                )
            } else {
                call.respond(HttpStatusCode.Unauthorized, mapOf("error" to "UNAUTHORIZED", "message" to "Not authenticated"))
            }
        }
        docsRoutes()
        workflowRoutes(startWorkflowUseCase, resumeAsyncWorkflowUseCase, definitionRepository, appJson, tenantRateLimiter)
        executionQueryRoutes(executionRepository)
        adminRoutes(adminOperationsUseCase, definitionRepository, appJson, auditLogRepository, policyEvaluator)
        taskAndSignalRoutes(taskQueueRepository, signalRepository, resumeAsyncWorkflowUseCase, executionRepository, adminOperationsUseCase, auditLogRepository, appJson)
        humanTaskAndStudioRoutes(humanTaskRepository, resumeAsyncWorkflowUseCase, executionRepository, yamlLoader, appJson)
        tenantRoutes(tenantUseCase)
        featureFlagRoutes(featureFlagUseCase)
    }
}

private fun initOpenTelemetry(): OpenTelemetrySdk? {
    if (GlobalOpenTelemetry.get() == io.opentelemetry.api.OpenTelemetry.noop()) {
        val resource = Resource.getDefault().merge(
            Resource.create(
                Attributes.of(
                    AttributeKey.stringKey("service.name"), "netivot",
                    AttributeKey.stringKey("service.version"), "1.0.0"
                )
            )
        )
        val tracerProviderBuilder = SdkTracerProvider.builder().setResource(resource)
        val otlpEndpoint = System.getenv("OTEL_EXPORTER_OTLP_ENDPOINT")?.takeIf { it.isNotBlank() }
        if (otlpEndpoint != null) {
            val exporter = OtlpGrpcSpanExporter.builder().setEndpoint(otlpEndpoint).build()
            tracerProviderBuilder.addSpanProcessor(BatchSpanProcessor.builder(exporter).build())
        }
        val sdk = OpenTelemetrySdk.builder()
            .setTracerProvider(tracerProviderBuilder.build())
            .setPropagators(ContextPropagators.create(W3CTraceContextPropagator.getInstance()))
            .build()
        val registered = runCatching { GlobalOpenTelemetry.set(sdk) }.isSuccess
        return if (registered) sdk else null
    }
    return null
}
