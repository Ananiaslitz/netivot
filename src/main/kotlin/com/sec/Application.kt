package com.sec

import com.sec.application.usecase.ProcessStuckExecutionsUseCase
import com.sec.application.usecase.ProcessTimeoutsUseCase
import com.sec.application.usecase.ResumeAsyncWorkflowUseCase
import com.sec.application.usecase.StartWorkflowUseCase
import com.sec.domain.engine.CompensationEngine
import com.sec.domain.engine.ConditionEvaluator
import com.sec.domain.engine.GraphValidator
import com.sec.domain.engine.SagaEngine
import com.sec.domain.port.ActionDispatcherPort
import com.sec.infrastructure.http.KtorActionDispatcher
import com.sec.infrastructure.persistence.DatabaseConfig
import com.sec.infrastructure.persistence.FlywayConfig
import com.sec.infrastructure.persistence.PostgresDefinitionRepository
import com.sec.infrastructure.persistence.PostgresExecutionRepository
import com.sec.infrastructure.worker.ReaperWorker
import com.sec.infrastructure.worker.TimeoutSchedulerWorker
import com.sec.infrastructure.yaml.YamlWorkflowLoader
import com.sec.interfaces.rest.configureGlobalErrorHandling
import com.sec.interfaces.rest.docsRoutes
import com.sec.interfaces.rest.executionQueryRoutes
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
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import io.micrometer.prometheusmetrics.PrometheusConfig
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry
import io.opentelemetry.api.GlobalOpenTelemetry
import io.opentelemetry.api.trace.propagation.W3CTraceContextPropagator
import io.opentelemetry.context.propagation.ContextPropagators
import io.opentelemetry.sdk.OpenTelemetrySdk
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import kotlinx.serialization.json.Json
import org.slf4j.event.Level
import javax.sql.DataSource

data class AppSettings(
    val dbConfig: DatabaseConfig = DatabaseConfig(
        jdbcUrl = System.getenv("DB_URL") ?: "jdbc:postgresql://localhost:5432/ktor_sec",
        username = System.getenv("DB_USER") ?: "sec_user",
        password = System.getenv("DB_PASSWORD") ?: "sec_password"
    ),
    val timeoutPollIntervalMs: Long = System.getenv("TIMEOUT_POLL_INTERVAL_MS")?.toLongOrNull() ?: 500L,
    val reaperPollIntervalMs: Long = System.getenv("REAPER_POLL_INTERVAL_MS")?.toLongOrNull() ?: 5_000L,
    val reaperStaleThresholdMs: Long = System.getenv("REAPER_STALE_THRESHOLD_MS")?.toLongOrNull() ?: 60_000L,
    val maxConcurrentExecutions: Int = System.getenv("MAX_CONCURRENT_EXECUTIONS")?.toIntOrNull() ?: 64,
    val envOverrides: Map<String, String> = emptyMap(),
    val startTimeoutWorker: Boolean = true,
    val startReaperWorker: Boolean = true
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
    customActionDispatcher: ActionDispatcherPort? = null
) {
    initOpenTelemetry()

    val appJson = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    val prometheusRegistry = PrometheusMeterRegistry(PrometheusConfig.DEFAULT)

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

    val dataSource = customDataSource ?: FlywayConfig.createDataSource(settings.dbConfig)
    FlywayConfig.migrate(dataSource)

    val definitionRepository = PostgresDefinitionRepository(dataSource)
    val executionRepository = PostgresExecutionRepository(dataSource, appJson)

    val conditionEvaluator = ConditionEvaluator()
    val graphValidator = GraphValidator(conditionEvaluator)
    val yamlLoader = YamlWorkflowLoader(
        graphValidator = graphValidator,
        envLookup = { key -> settings.envOverrides[key] ?: System.getenv(key) }
    )

    // Load, validate, and verify checksums of all workflows before serving traffic
    val definitions = yamlLoader.loadFromClasspath("workflows")
    runBlocking {
        definitions.forEach { definitionRepository.upsertAndVerify(it) }
    }

    val actionDispatcher = customActionDispatcher ?: KtorActionDispatcher(json = appJson)
    val compensationEngine = CompensationEngine(executionRepository, actionDispatcher)
    val sagaEngine = SagaEngine(executionRepository, actionDispatcher, conditionEvaluator, compensationEngine)

    val executionSemaphore = Semaphore(settings.maxConcurrentExecutions)
    val startWorkflowUseCase = StartWorkflowUseCase(definitionRepository, executionRepository, sagaEngine, executionSemaphore)
    val resumeAsyncWorkflowUseCase = ResumeAsyncWorkflowUseCase(definitionRepository, executionRepository, sagaEngine, executionSemaphore)
    val processTimeoutsUseCase = ProcessTimeoutsUseCase(definitionRepository, executionRepository, sagaEngine)
    val processStuckExecutionsUseCase = ProcessStuckExecutionsUseCase(definitionRepository, executionRepository, sagaEngine)

    val timeoutWorker = TimeoutSchedulerWorker(
        processTimeoutsUseCase = processTimeoutsUseCase,
        pollIntervalMs = settings.timeoutPollIntervalMs
    )
    val reaperWorker = ReaperWorker(
        processStuckExecutionsUseCase = processStuckExecutionsUseCase,
        pollIntervalMs = settings.reaperPollIntervalMs,
        staleThresholdMs = settings.reaperStaleThresholdMs
    )

    if (settings.startTimeoutWorker) {
        monitor.subscribe(ApplicationStarted) {
            timeoutWorker.start()
        }
    }
    if (settings.startReaperWorker) {
        monitor.subscribe(ApplicationStarted) {
            reaperWorker.start()
        }
    }
    monitor.subscribe(ApplicationStopping) {
        timeoutWorker.stop()
        reaperWorker.stop()
    }

    routing {
        get("/health") {
            call.respondText("OK", status = HttpStatusCode.OK)
        }
        get("/metrics") {
            call.respondText(prometheusRegistry.scrape())
        }
        docsRoutes()
        workflowRoutes(startWorkflowUseCase, resumeAsyncWorkflowUseCase, definitionRepository, appJson)
        executionQueryRoutes(executionRepository)
    }
}

private fun initOpenTelemetry() {
    if (GlobalOpenTelemetry.get() == io.opentelemetry.api.OpenTelemetry.noop()) {
        val sdk = OpenTelemetrySdk.builder()
            .setPropagators(ContextPropagators.create(W3CTraceContextPropagator.getInstance()))
            .build()
        runCatching { GlobalOpenTelemetry.set(sdk) }
    }
}
