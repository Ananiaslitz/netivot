package com.sec.infrastructure.http

import com.sec.domain.model.ActionSpec
import com.sec.domain.port.ActionDispatcherPort
import com.sec.domain.port.ActionResult
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.header
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import io.ktor.serialization.kotlinx.json.json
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
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.random.Random

class HostCircuitBreaker(
    private val failureThreshold: Int = 5,
    private val openDurationMs: Long = 10_000L
) {
    private class HostState {
        val consecutiveFailures = AtomicInteger(0)
        val openUntilMs = AtomicLong(0L)
        val halfOpenProbeInFlight = AtomicBoolean(false)
    }

    private val states = ConcurrentHashMap<String, HostState>()

    fun allowRequest(host: String): Boolean {
        val state = states[host] ?: return true
        val openUntil = state.openUntilMs.get()
        if (openUntil == 0L) return true
        if (System.currentTimeMillis() < openUntil) return false
        // HALF_OPEN: allow only a single probe request concurrently
        return state.halfOpenProbeInFlight.compareAndSet(false, true)
    }

    fun recordSuccess(host: String) {
        states[host]?.let {
            it.consecutiveFailures.set(0)
            it.openUntilMs.set(0L)
            it.halfOpenProbeInFlight.set(false)
        }
    }

    fun recordFailure(host: String) {
        val state = states.computeIfAbsent(host) { HostState() }
        state.halfOpenProbeInFlight.set(false)
        val failures = state.consecutiveFailures.incrementAndGet()
        if (failures >= failureThreshold) {
            state.openUntilMs.set(System.currentTimeMillis() + openDurationMs)
        }
    }
}

class KtorActionDispatcher(
    private val httpClient: HttpClient = defaultHttpClient(),
    private val json: Json = Json { ignoreUnknownKeys = true },
    private val circuitBreaker: HostCircuitBreaker = HostCircuitBreaker(),
    private val baseBackoffMs: Long = 100L,
    private val maxBackoffMs: Long = 2_000L
) : ActionDispatcherPort {

    private val logger = LoggerFactory.getLogger(KtorActionDispatcher::class.java)

    override suspend fun dispatch(
        action: ActionSpec,
        executionId: UUID,
        idempotencyKey: String,
        traceId: String?,
        payload: JsonObject,
        fencingToken: Long?
    ): ActionResult {
        val hostKey = runCatching { URI(action.url).authority ?: action.url }.getOrDefault(action.url)
        if (!circuitBreaker.allowRequest(hostKey)) {
            return ActionResult.Failure(
                statusCode = null,
                errorMessage = "Circuit breaker OPEN for host '$hostKey'"
            )
        }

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
                    withTimeout(action.timeoutMs) {
                        val response = httpClient.request(action.url) {
                            method = HttpMethod.parse(action.method)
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

                        val bodyText = response.bodyAsText()
                        span.setAttribute("http.status_code", response.status.value.toLong())
                        val parsedBody = parseJsonObjectOrEmpty(bodyText)

                        if (response.status.isSuccess()) {
                            ActionResult.Success(response.status.value, parsedBody)
                        } else {
                            ActionResult.Failure(
                                statusCode = response.status.value,
                                errorMessage = "HTTP ${response.status.value} from ${action.url}: $bodyText",
                                body = parsedBody
                            )
                        }
                    }
                }

                if (result is ActionResult.Success) {
                    circuitBreaker.recordSuccess(hostKey)
                    return result
                }

                lastFailure = result as ActionResult.Failure
                span.setStatus(StatusCode.ERROR, lastFailure.errorMessage)
                val code = lastFailure.statusCode
                if (code != null && code in 400..499 && code != 408 && code != 429) {
                    circuitBreaker.recordSuccess(hostKey)
                    return lastFailure
                }
                circuitBreaker.recordFailure(hostKey)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                span.recordException(e)
                span.setStatus(StatusCode.ERROR, e.message ?: "Dispatch error")
                circuitBreaker.recordFailure(hostKey)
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

    private fun parseJsonObjectOrEmpty(raw: String): JsonObject {
        if (raw.isBlank()) return JsonObject(emptyMap())
        return runCatching {
            json.decodeFromString(JsonObject.serializer(), raw)
        }.getOrElse {
            JsonObject(emptyMap())
        }
    }

    companion object {
        private val W3C_TRACEPARENT_REGEX = Regex("^[0-9a-f]{2}-[0-9a-f]{32}-[0-9a-f]{16}-[0-9a-f]{2}$")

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
