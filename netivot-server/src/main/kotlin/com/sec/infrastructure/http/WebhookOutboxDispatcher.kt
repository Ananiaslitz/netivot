package com.sec.infrastructure.http

import com.sec.domain.model.OutboxMessage
import com.sec.domain.port.OutboxDispatcherPort
import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import io.opentelemetry.api.GlobalOpenTelemetry
import io.opentelemetry.context.Context
import io.opentelemetry.context.propagation.TextMapSetter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.slf4j.LoggerFactory

/**
 * CNCF CloudEvents 1.0 structured-content-mode envelope for Outbox events.
 */
@Serializable
data class CloudEventEnvelope(
    val specversion: String = "1.0",
    val id: String,
    val source: String = "urn:netivot:engine",
    val type: String,
    val subject: String,
    val time: String,
    val datacontenttype: String = "application/json",
    val data: JsonObject
)

class WebhookOutboxDispatcher(
    private val webhookUrl: String? = System.getenv("OUTBOX_WEBHOOK_URL")?.takeIf { it.isNotBlank() },
    private val httpClient: HttpClient = KtorActionDispatcher.defaultHttpClient(),
    private val json: Json = Json { ignoreUnknownKeys = true; encodeDefaults = true },
    private val allowPrivateUrls: Boolean = (System.getenv("OUTBOX_ALLOW_PRIVATE_URLS")?.toBoolean() ?: false)
) : OutboxDispatcherPort {

    private val logger = LoggerFactory.getLogger(WebhookOutboxDispatcher::class.java)

    override suspend fun publish(message: OutboxMessage): Boolean {
        val url = webhookUrl
        if (url == null) {
            logger.debug("Outbox CloudEvent {} ({}) acknowledged (no OUTBOX_WEBHOOK_URL configured)", message.id, message.eventType)
            return true
        }
        return try {
            SsrfGuard.validateWebhookUrl(url, allowPrivateUrls)
            val envelope = CloudEventEnvelope(
                id = message.id.toString(),
                type = "dev.netivot.saga.${message.eventType.name.lowercase()}",
                subject = message.executionId.toString(),
                time = message.createdAt.toString(),
                data = message.payload
            )
            val body = json.encodeToString(CloudEventEnvelope.serializer(), envelope)
            val response = withTimeout(5_000L) {
                httpClient.post(url) {
                    contentType(ContentType.parse("application/cloudevents+json"))
                    header("Idempotency-Key", message.id.toString())
                    GlobalOpenTelemetry.getPropagators().textMapPropagator.inject(
                        Context.current(),
                        this,
                        TextMapSetter { builder, key, value ->
                            builder?.header(key, value)
                        }
                    )
                    setBody(body)
                }
            }
            response.status.isSuccess()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.warn("Failed to publish CloudEvent {} to {}: {}", message.id, url, e.message)
            false
        }
    }
}
