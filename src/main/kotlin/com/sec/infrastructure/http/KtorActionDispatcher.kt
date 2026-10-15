package com.sec.infrastructure.http

import com.sec.domain.model.ActionSpec
import com.sec.domain.port.ActionDispatcherPort
import com.sec.domain.port.ActionResult
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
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
import io.opentelemetry.context.Context
import io.opentelemetry.context.propagation.TextMapSetter
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.slf4j.LoggerFactory
import java.util.UUID

class KtorActionDispatcher(
    private val httpClient: HttpClient = defaultHttpClient(),
    private val json: Json = Json { ignoreUnknownKeys = true }
) : ActionDispatcherPort {

    private val logger = LoggerFactory.getLogger(KtorActionDispatcher::class.java)

    override suspend fun dispatch(
        action: ActionSpec,
        executionId: UUID,
        idempotencyKey: String,
        traceId: String?,
        payload: JsonObject
    ): ActionResult {
        val maxAttempts = (action.retries + 1).coerceAtLeast(1)
        var lastFailure: ActionResult.Failure? = null

        for (attempt in 1..maxAttempts) {
            try {
                val result = withTimeout(action.timeoutMs) {
                    val response = httpClient.request(action.url) {
                        method = HttpMethod.parse(action.method)
                        contentType(ContentType.Application.Json)
                        header("Idempotency-Key", idempotencyKey)
                        header("X-Execution-Id", executionId.toString())
                        if (!traceId.isNullOrBlank()) {
                            header("X-Trace-Id", traceId)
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

                if (result is ActionResult.Success) {
                    return result
                }
                lastFailure = result as ActionResult.Failure
                // Do not retry 4xx client/business rejections unless 408/429
                val code = lastFailure.statusCode
                if (code != null && code in 400..499 && code != 408 && code != 429) {
                    return lastFailure
                }
            } catch (e: Exception) {
                logger.warn(
                    "Action dispatch attempt {}/{} failed for executionId={} url={}: {}",
                    attempt, maxAttempts, executionId, action.url, e.message
                )
                lastFailure = ActionResult.Failure(
                    statusCode = null,
                    errorMessage = e.message ?: e::class.simpleName ?: "Unknown dispatch error"
                )
            }

            if (attempt < maxAttempts) {
                delay(100L * attempt)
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
        fun defaultHttpClient(): HttpClient = HttpClient(CIO) {
            install(ContentNegotiation) {
                json(Json { ignoreUnknownKeys = true })
            }
        }
    }
}
