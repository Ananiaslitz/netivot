package com.sec.infrastructure.http

import com.sec.domain.model.ActionSpec
import com.sec.domain.port.ActionDispatcherPort
import com.sec.domain.port.ActionResult
import io.github.resilience4j.bulkhead.BulkheadConfig
import io.github.resilience4j.bulkhead.BulkheadFullException
import io.github.resilience4j.bulkhead.BulkheadRegistry
import io.github.resilience4j.circuitbreaker.CallNotPermittedException
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry
import io.github.resilience4j.kotlin.bulkhead.executeSuspendFunction as executeWithBulkhead
import io.github.resilience4j.kotlin.circuitbreaker.executeSuspendFunction as executeWithCircuitBreaker
import io.github.resilience4j.micrometer.tagged.TaggedBulkheadMetrics
import io.github.resilience4j.micrometer.tagged.TaggedCircuitBreakerMetrics
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.timeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.header
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.ContentType
import io.ktor.utils.io.readRemaining
import kotlinx.io.readByteArray
import io.ktor.http.HttpMethod
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import io.ktor.serialization.kotlinx.json.json
import io.micrometer.core.instrument.MeterRegistry
import io.opentelemetry.api.GlobalOpenTelemetry
import io.opentelemetry.api.trace.SpanKind
import io.opentelemetry.api.trace.StatusCode
import io.opentelemetry.context.Context
import io.opentelemetry.context.propagation.TextMapSetter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.slf4j.LoggerFactory
import java.net.URI
import java.time.Duration
import java.util.UUID
import kotlin.random.Random

class KtorActionDispatcher(
    private val httpClient: HttpClient = defaultHttpClient(),
    private val json: Json = Json { ignoreUnknownKeys = true },
    private val circuitBreakerRegistry: CircuitBreakerRegistry = defaultCircuitBreakerRegistry(),
    private val bulkheadRegistry: BulkheadRegistry = defaultBulkheadRegistry(),
    meterRegistry: MeterRegistry? = null,
    private val baseBackoffMs: Long = 100L,
    private val maxBackoffMs: Long = 2_000L
) : ActionDispatcherPort {

    private val logger = LoggerFactory.getLogger(KtorActionDispatcher::class.java)

    init {
        if (meterRegistry != null) {
            TaggedCircuitBreakerMetrics.ofCircuitBreakerRegistry(circuitBreakerRegistry).bindTo(meterRegistry)
            TaggedBulkheadMetrics.ofBulkheadRegistry(bulkheadRegistry).bindTo(meterRegistry)
        }
    }

    override suspend fun dispatch(
        action: ActionSpec,
        executionId: UUID,
        idempotencyKey: String,
        traceId: String?,
        payload: JsonObject,
        fencingToken: Long?
    ): ActionResult {
        val rawHostKey = runCatching { URI(action.url).authority ?: action.url }.getOrDefault(action.url)
        val hostKey = if (circuitBreakerRegistry.find(rawHostKey).isPresent ||
            circuitBreakerRegistry.allCircuitBreakers.size < MAX_CIRCUIT_BREAKER_HOSTS
        ) {
            rawHostKey
        } else {
            "_overflow_host"
        }
        val circuitBreaker = circuitBreakerRegistry.circuitBreaker(hostKey)
        val bulkhead = bulkheadRegistry.bulkhead(hostKey)

        val maxAttempts = (action.retries + 1).coerceAtLeast(1)
        var lastFailure: ActionResult.Failure? = null

        for (attempt in 1..maxAttempts) {
            val tracer = GlobalOpenTelemetry.getTracer("com.sec.http")
            val span = tracer.spanBuilder("http.client.${action.method}")
                .setSpanKind(SpanKind.CLIENT)
                .setAttribute("http.method", action.method)
                .setAttribute("url.full", action.url)
                .setAttribute("saga.execution_id", executionId.toString())
                .setAttribute("saga.attempt", attempt.toLong())
                .startSpan()
            try {
                val result = span.makeCurrent().use {
                    circuitBreaker.executeWithCircuitBreaker {
                        bulkhead.executeWithBulkhead {
                            executeSingleHttpAttempt(action, executionId, idempotencyKey, traceId, payload, fencingToken)
                        }
                    }
                }

                if (result is ActionResult.Success) {
                    return result
                }

                lastFailure = result as ActionResult.Failure
                span.setStatus(StatusCode.ERROR, lastFailure.errorMessage)
                val code = lastFailure.statusCode
                if (code != null && code in 400..499 && code != 408 && code != 429) {
                    return lastFailure
                }
            } catch (e: CallNotPermittedException) {
                span.setStatus(StatusCode.ERROR, "CircuitBreaker OPEN for '$hostKey'")
                return ActionResult.Failure(
                    statusCode = null,
                    errorMessage = "Circuit breaker OPEN for host '$hostKey'"
                )
            } catch (e: BulkheadFullException) {
                span.setStatus(StatusCode.ERROR, "Bulkhead FULL for '$hostKey'")
                return ActionResult.Failure(
                    statusCode = 429,
                    errorMessage = "Bulkhead FULL for host '$hostKey'"
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                span.recordException(e)
                span.setStatus(StatusCode.ERROR, e.message ?: "Dispatch error")
                logger.warn(
                    "Action dispatch attempt {}/{} failed for executionId={} url={}: {}",
                    attempt, maxAttempts, executionId, action.url, e.message
                )
                lastFailure = ActionResult.Failure(
                    statusCode = null,
                    errorMessage = e.message ?: e::class.simpleName ?: "Unknown dispatch error"
                )
            } finally {
                span.end()
            }

            if (attempt < maxAttempts) {
                val shift = (attempt - 1).coerceAtMost(30)
                val cap = minOf(maxBackoffMs, baseBackoffMs * (1L shl shift))
                val jitterDelay = if (cap > 0) Random.nextLong(0, cap + 1) else 0L
                delay(jitterDelay)
            }
        }

        return lastFailure ?: ActionResult.Failure(errorMessage = "Action failed after $maxAttempts attempts")
    }

    private suspend fun executeSingleHttpAttempt(
        action: ActionSpec,
        executionId: UUID,
        idempotencyKey: String,
        traceId: String?,
        payload: JsonObject,
        fencingToken: Long?
    ): ActionResult = withTimeout(action.timeoutMs) {
        val response = httpClient.request(action.url) {
            method = HttpMethod.parse(action.method)
            timeout {
                requestTimeoutMillis = action.timeoutMs
                socketTimeoutMillis = action.timeoutMs
            }
            contentType(ContentType.Application.Json)
            header("Idempotency-Key", idempotencyKey)
            header("X-Execution-Id", executionId.toString())
            if (fencingToken != null) {
                header("X-Fencing-Token", fencingToken.toString())
            }
            if (!traceId.isNullOrBlank()) {
                header("X-Trace-Id", traceId)
                if (W3C_TRACEPARENT_REGEX.matches(traceId)) {
                    header("traceparent", traceId)
                }
            }
            GlobalOpenTelemetry.getPropagators().textMapPropagator.inject(
                Context.current(),
                this,
                TextMapSetter { builder, key, value ->
                    builder?.header(key, value)
                }
            )
            if (method != HttpMethod.Get && method != HttpMethod.Delete) {
                setBody(json.encodeToString(JsonObject.serializer(), payload))
            }
        }

        val bodyBytes = response.bodyAsChannel().readRemaining(MAX_RESPONSE_BYTES).readByteArray()
        val bodyText = bodyBytes.toString(Charsets.UTF_8)
        val parsedBody = parseJsonObjectOrEmpty(bodyText)

        if (response.status.isSuccess()) {
            ActionResult.Success(response.status.value, parsedBody)
        } else {
            ActionResult.Failure(
                statusCode = response.status.value,
                errorMessage = "HTTP ${response.status.value} from ${action.url}: ${bodyText.take(1024)}",
                body = parsedBody
            )
        }
    }

    private fun parseJsonObjectOrEmpty(raw: String): JsonObject {
        if (raw.isBlank()) return JsonObject(emptyMap())
        return runCatching {
            json.decodeFromString(JsonObject.serializer(), raw)
        }.getOrElse {
            JsonObject(emptyMap())
        }
    }

    companion object {
        private const val MAX_CIRCUIT_BREAKER_HOSTS = 256
        private const val MAX_RESPONSE_BYTES = 1_048_576L // 1 MB cap against OOM from huge downstream responses
        private val W3C_TRACEPARENT_REGEX = Regex("^[0-9a-f]{2}-[0-9a-f]{32}-[0-9a-f]{16}-[0-9a-f]{2}$")

        fun defaultCircuitBreakerRegistry(): CircuitBreakerRegistry {
            val config = CircuitBreakerConfig.custom()
                .failureRateThreshold(50f)
                .slidingWindowType(CircuitBreakerConfig.SlidingWindowType.COUNT_BASED)
                .slidingWindowSize(10)
                .minimumNumberOfCalls(5)
                .waitDurationInOpenState(Duration.ofSeconds(10))
                .permittedNumberOfCallsInHalfOpenState(2)
                .recordResult { result ->
                    result is ActionResult.Failure &&
                        (result.statusCode == null || result.statusCode !in 400..499 || result.statusCode == 408 || result.statusCode == 429)
                }
                .build()
            return CircuitBreakerRegistry.of(config)
        }

        fun defaultBulkheadRegistry(maxConcurrentCalls: Int = 64): BulkheadRegistry {
            val config = BulkheadConfig.custom()
                .maxConcurrentCalls(maxConcurrentCalls)
                .maxWaitDuration(Duration.ofMillis(250))
                .build()
            return BulkheadRegistry.of(config)
        }

        fun defaultHttpClient(): HttpClient = HttpClient(CIO) {
            install(ContentNegotiation) {
                json(Json { ignoreUnknownKeys = true })
            }
            install(HttpTimeout) {
                connectTimeoutMillis = 3_000L
                requestTimeoutMillis = 10_000L
                socketTimeoutMillis = 10_000L
            }
        }
    }
}
