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
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.slf4j.LoggerFactory

@Serializable
private data class OutboxWebhookPayload(
    val id: String,
    val executionId: String,
    val eventType: String,
    val payload: JsonObject,
    val createdAt: String
)

class WebhookOutboxDispatcher(
    private val webhookUrl: String? = System.getenv("OUTBOX_WEBHOOK_URL")?.takeIf { it.isNotBlank() },
    private val httpClient: HttpClient = KtorActionDispatcher.defaultHttpClient(),
    private val json: Json = Json { ignoreUnknownKeys = true }
) : OutboxDispatcherPort {

    private val logger = LoggerFactory.getLogger(WebhookOutboxDispatcher::class.java)

    override suspend fun publish(message: OutboxMessage): Boolean {
        val url = webhookUrl
        if (url == null) {
            logger.debug("Outbox event {} ({}) acknowledged (no OUTBOX_WEBHOOK_URL configured)", message.id, message.eventType)
            return true
        }
        return try {
            val body = json.encodeToString(
                OutboxWebhookPayload.serializer(),
                OutboxWebhookPayload(
                    id = message.id.toString(),
                    executionId = message.executionId.toString(),
                    eventType = message.eventType.name,
                    payload = message.payload,
                    createdAt = message.createdAt.toString()
                )
            )
            val response = withTimeout(5_000L) {
                httpClient.post(url) {
                    contentType(ContentType.Application.Json)
                    header("Idempotency-Key", message.id.toString())
                    setBody(body)
                }
            }
            response.status.isSuccess()
        } catch (e: Exception) {
            logger.warn("Failed to publish outbox message {} to {}: {}", message.id, url, e.message)
            false
        }
    }
}
