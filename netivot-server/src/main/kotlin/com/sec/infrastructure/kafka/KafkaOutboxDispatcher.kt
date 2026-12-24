package com.sec.infrastructure.kafka

import com.sec.domain.model.OutboxMessage
import com.sec.domain.port.OutboxDispatcherPort
import com.sec.infrastructure.http.CloudEventEnvelope
import io.opentelemetry.api.GlobalOpenTelemetry
import io.opentelemetry.context.Context
import io.opentelemetry.context.propagation.TextMapSetter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.Json
import org.apache.kafka.clients.producer.KafkaProducer
import org.apache.kafka.clients.producer.ProducerConfig
import org.apache.kafka.clients.producer.ProducerRecord
import org.apache.kafka.common.serialization.StringSerializer
import org.slf4j.LoggerFactory
import java.nio.charset.StandardCharsets
import java.time.Duration
import java.util.Properties
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class KafkaOutboxDispatcher(
    bootstrapServers: String,
    private val topic: String = "netivot.saga.events",
    private val json: Json = Json { ignoreUnknownKeys = true; encodeDefaults = true },
    private val producer: KafkaProducer<String, String> = defaultProducer(bootstrapServers)
) : OutboxDispatcherPort, AutoCloseable {

    private val logger = LoggerFactory.getLogger(KafkaOutboxDispatcher::class.java)

    override suspend fun publish(message: OutboxMessage): Boolean {
        return try {
            val eventType = "dev.netivot.saga.${message.eventType.name.lowercase()}"
            val envelope = CloudEventEnvelope(
                id = message.id.toString(),
                type = eventType,
                subject = message.executionId.toString(),
                time = message.createdAt.toString(),
                data = message.payload
            )
            val body = json.encodeToString(CloudEventEnvelope.serializer(), envelope)
            val record = ProducerRecord(topic, message.executionId.toString(), body).apply {
                headers().add("ce_specversion", "1.0".toByteArray(StandardCharsets.UTF_8))
                headers().add("ce_id", message.id.toString().toByteArray(StandardCharsets.UTF_8))
                headers().add("ce_source", envelope.source.toByteArray(StandardCharsets.UTF_8))
                headers().add("ce_type", eventType.toByteArray(StandardCharsets.UTF_8))
                headers().add("ce_subject", message.executionId.toString().toByteArray(StandardCharsets.UTF_8))
                headers().add("Idempotency-Key", message.id.toString().toByteArray(StandardCharsets.UTF_8))
                GlobalOpenTelemetry.getPropagators().textMapPropagator.inject(
                    Context.current(),
                    this,
                    TextMapSetter { carrier, key, value ->
                        carrier?.headers()?.add(key, value.toByteArray(StandardCharsets.UTF_8))
                    }
                )
            }

            suspendCancellableCoroutine<Unit> { cont ->
                producer.send(record) { _, exception ->
                    if (exception != null) {
                        if (cont.isActive) cont.resumeWithException(exception)
                    } else {
                        if (cont.isActive) cont.resume(Unit)
                    }
                }
            }
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.warn("Failed to publish Outbox CloudEvent {} to Kafka topic {}: {}", message.id, topic, e.message)
            false
        }
    }

    override fun close() {
        runCatching { producer.close(Duration.ofSeconds(5)) }
    }

    companion object {
        fun defaultProducer(
            bootstrapServers: String,
            securityConfig: KafkaSecurityConfig = KafkaSecurityConfig.fromEnv()
        ): KafkaProducer<String, String> {
            val props = Properties().apply {
                put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers)
                put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer::class.java.name)
                put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer::class.java.name)
                put(ProducerConfig.ACKS_CONFIG, "all")
                put(ProducerConfig.ENABLE_IDEMPOTENCE_CONFIG, "true")
                put(ProducerConfig.RETRIES_CONFIG, Int.MAX_VALUE.toString())
                put(ProducerConfig.DELIVERY_TIMEOUT_MS_CONFIG, "30000")
                put(ProducerConfig.MAX_IN_FLIGHT_REQUESTS_PER_CONNECTION, "5")
                securityConfig.applyTo(this)
            }
            return KafkaProducer(props)
        }
    }
}

class CompositeOutboxDispatcher(
    private val dispatchers: List<OutboxDispatcherPort>
) : OutboxDispatcherPort, AutoCloseable {
    override suspend fun publish(message: OutboxMessage): Boolean {
        if (dispatchers.isEmpty()) return true
        var allOk = true
        for (dispatcher in dispatchers) {
            if (!dispatcher.publish(message)) {
                allOk = false
            }
        }
        return allOk
    }

    override fun close() {
        dispatchers.forEach { d ->
            if (d is AutoCloseable) runCatching { d.close() }
        }
    }
}
