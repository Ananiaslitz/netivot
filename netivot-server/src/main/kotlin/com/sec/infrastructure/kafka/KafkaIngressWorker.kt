package com.sec.infrastructure.kafka

import com.sec.application.usecase.ResumeAsyncWorkflowUseCase
import com.sec.application.usecase.StartWorkflowUseCase
import com.sec.domain.model.ExecutionNotFoundException
import com.sec.domain.model.InvalidExecutionStateException
import com.sec.domain.model.OptimisticLockException
import com.sec.domain.model.TenantNotFoundException
import com.sec.domain.model.TenantSuspendedException
import com.sec.domain.model.WorkflowNotFoundException
import io.opentelemetry.api.GlobalOpenTelemetry
import io.opentelemetry.api.trace.SpanKind
import io.opentelemetry.api.trace.StatusCode
import io.opentelemetry.context.Context
import io.opentelemetry.context.propagation.TextMapGetter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.apache.kafka.clients.consumer.ConsumerConfig
import org.apache.kafka.clients.consumer.ConsumerRecord
import org.apache.kafka.clients.consumer.CooperativeStickyAssignor
import org.apache.kafka.clients.consumer.KafkaConsumer
import org.apache.kafka.clients.consumer.OffsetAndMetadata
import org.apache.kafka.clients.producer.KafkaProducer
import org.apache.kafka.clients.producer.ProducerRecord
import org.apache.kafka.common.TopicPartition
import org.apache.kafka.common.errors.WakeupException
import org.apache.kafka.common.serialization.StringDeserializer
import org.slf4j.LoggerFactory
import java.nio.charset.StandardCharsets
import java.time.Duration
import java.util.Properties
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

data class KafkaIngressConfig(
    val bootstrapServers: String,
    val groupId: String = "netivot-ingress",
    val startTopics: List<String> = listOf("netivot.workflow.start"),
    val resumeTopics: List<String> = listOf("netivot.workflow.resume"),
    val dlqSuffix: String = ".dlq",
    val pollTimeoutMs: Long = 200L,
    val autoOffsetReset: String = "earliest"
)

class KafkaIngressWorker(
    private val config: KafkaIngressConfig,
    private val startWorkflowUseCase: StartWorkflowUseCase,
    private val resumeAsyncWorkflowUseCase: ResumeAsyncWorkflowUseCase,
    private val executionSemaphore: Semaphore? = null,
    private val json: Json = Json { ignoreUnknownKeys = true },
    private val consumer: KafkaConsumer<String, String> = defaultConsumer(config),
    private val dlqProducer: KafkaProducer<String, String> = KafkaOutboxDispatcher.defaultProducer(config.bootstrapServers),
    private val resumeSemaphore: Semaphore? = null
) {
    private val logger = LoggerFactory.getLogger(KafkaIngressWorker::class.java)
    private val consumerDispatcher = Dispatchers.IO.limitedParallelism(1)
    private val scope = CoroutineScope(SupervisorJob() + consumerDispatcher)
    private val running = AtomicBoolean(false)
    private var job: Job? = null

    fun start() {
        val allTopics = (config.startTopics + config.resumeTopics).distinct()
        if (allTopics.isEmpty() || !running.compareAndSet(false, true)) return

        logger.info(
            "Starting KafkaIngressWorker groupId={} startTopics={} resumeTopics={}",
            config.groupId, config.startTopics, config.resumeTopics
        )
        consumer.subscribe(allTopics)

        job = scope.launch {
            try {
                while (isActive && running.get()) {
                    handleBackpressure()
                    val records = consumer.poll(Duration.ofMillis(config.pollTimeoutMs))
                    if (records.isEmpty) continue

                    val succeeded = java.util.concurrent.ConcurrentHashMap.newKeySet<Pair<TopicPartition, Long>>()
                    val byPartitionKey = records.groupBy { rec ->
                        rec.key()?.takeIf { it.isNotBlank() } ?: "${rec.topic()}:${rec.partition()}"
                    }
                    coroutineScope {
                        byPartitionKey.values.map { groupRecords ->
                            async(Dispatchers.IO) {
                                for (record in groupRecords) {
                                    val ok = processRecordSafely(record)
                                    if (ok) {
                                        succeeded.add(TopicPartition(record.topic(), record.partition()) to record.offset())
                                    } else {
                                        break
                                    }
                                }
                            }
                        }.awaitAll()
                    }

                    val offsetsToCommit = mutableMapOf<TopicPartition, OffsetAndMetadata>()
                    for (tp in records.partitions()) {
                        var contiguousEndOffset: Long? = null
                        for (rec in records.records(tp)) {
                            if (succeeded.contains(tp to rec.offset())) {
                                contiguousEndOffset = rec.offset() + 1
                            } else {
                                break
                            }
                        }
                        if (contiguousEndOffset != null) {
                            offsetsToCommit[tp] = OffsetAndMetadata(contiguousEndOffset)
                        }
                    }

                    if (offsetsToCommit.isNotEmpty()) {
                        consumer.commitSync(offsetsToCommit)
                    }
                }
            } catch (_: WakeupException) {
                // Expected during graceful shutdown
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (running.get()) {
                    logger.error("Fatal error in KafkaIngressWorker loop: {}", e.message, e)
                }
            } finally {
                runCatching { consumer.close(Duration.ofSeconds(5)) }
                runCatching { dlqProducer.close(Duration.ofSeconds(5)) }
            }
        }
    }

    private suspend fun handleBackpressure() {
        if (executionSemaphore == null && resumeSemaphore == null) return
        var paused = false
        while (running.get() && (
                (executionSemaphore != null && executionSemaphore.availablePermits <= 0) ||
                    (resumeSemaphore != null && resumeSemaphore.availablePermits <= 0)
                )
        ) {
            val assigned = consumer.assignment()
            if (assigned.isNotEmpty() && !paused) {
                consumer.pause(assigned)
                paused = true
                logger.warn("Execution/Resume semaphore saturated; paused Kafka partitions={}", assigned)
            }
            consumer.poll(Duration.ZERO)
            delay(50L)
        }
        if (paused) {
            val pausedSet = consumer.paused()
            if (pausedSet.isNotEmpty()) {
                consumer.resume(pausedSet)
                logger.info("Resumed Kafka partitions={} after capacity freed", pausedSet)
            }
        }
    }

    private suspend fun processRecordSafely(record: ConsumerRecord<String, String>): Boolean {
        val parentCtx = GlobalOpenTelemetry.getPropagators().textMapPropagator.extract(
            Context.root(),
            record,
            KAFKA_TEXT_MAP_GETTER
        )
        val span = GlobalOpenTelemetry.getTracer("com.sec.kafka")
            .spanBuilder("kafka.consume.${record.topic()}")
            .setParent(parentCtx)
            .setSpanKind(SpanKind.CONSUMER)
            .setAttribute("messaging.system", "kafka")
            .setAttribute("messaging.destination.name", record.topic())
            .setAttribute("messaging.kafka.destination.partition", record.partition().toLong())
            .setAttribute("messaging.kafka.message.offset", record.offset())
            .startSpan()

        return try {
            span.makeCurrent().use {
                dispatchRecord(record)
            }
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            span.recordException(e)
            span.setStatus(StatusCode.ERROR, e.message ?: "Kafka ingress error")
            if (isDeterministicFailure(e)) {
                logger.warn(
                    "Routing deterministic failure / poison pill from topic={} partition={} offset={} to DLQ: {}",
                    record.topic(), record.partition(), record.offset(), e.message
                )
                sendToDlq(record, e)
                true
            } else {
                logger.warn(
                    "Transient failure processing topic={} partition={} offset={}; will retry without committing offset: {}",
                    record.topic(), record.partition(), record.offset(), e.message
                )
                false
            }
        } finally {
            span.end()
        }
    }

    private suspend fun dispatchRecord(record: ConsumerRecord<String, String>) {
        val root = json.parseToJsonElement(record.value()).jsonObject
        val tenantId = header(record, "x-tenant-id")
            ?: root["tenant_id"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }
            ?: "default"
        val traceId = header(record, "traceparent")
            ?: header(record, "x-trace-id")
            ?: UUID.randomUUID().toString()
        val idempotencyKey = header(record, "x-idempotency-key")
            ?: header(record, "Idempotency-Key")
            ?: root["idempotency_key"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }
            ?: "kafka:${record.topic()}:${record.partition()}:${record.offset()}"

        when {
            record.topic() in config.startTopics -> {
                val workflowName = header(record, "x-workflow-name")
                    ?: root["workflow"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }
                    ?: throw IllegalArgumentException("Missing 'workflow' name in Kafka start message")
                val correlationId = header(record, "x-correlation-id")
                    ?: root["correlation_id"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }
                    ?: record.key()?.takeIf { it.isNotBlank() }
                val payload = root["payload"]?.jsonObject ?: JsonObject(emptyMap())

                startWorkflowUseCase.execute(
                    workflowName = workflowName,
                    idempotencyKey = idempotencyKey,
                    correlationId = correlationId,
                    initialPayload = payload,
                    traceId = traceId,
                    tenantId = tenantId
                )
            }
            record.topic() in config.resumeTopics -> {
                val correlationId = header(record, "x-correlation-id")
                    ?: root["correlation_id"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }
                    ?: record.key()?.takeIf { it.isNotBlank() }
                    ?: throw IllegalArgumentException("Missing 'correlation_id' in Kafka resume message")
                val event = root["event"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }
                    ?: throw IllegalArgumentException("Missing 'event' in Kafka resume message")
                val data = root["data"]?.jsonObject ?: JsonObject(emptyMap())

                val backoffs = longArrayOf(100L, 250L, 500L, 1000L, 2000L)
                var attempt = 0
                while (true) {
                    try {
                        resumeAsyncWorkflowUseCase.execute(
                            correlationId = correlationId,
                            event = event,
                            data = data,
                            idempotencyKey = idempotencyKey,
                            tenantId = tenantId
                        )
                        break
                    } catch (e: InvalidExecutionStateException) {
                        if (e.message?.contains("RUNNING") == true && attempt < backoffs.size) {
                            delay(backoffs[attempt++])
                        } else {
                            throw e
                        }
                    } catch (e: OptimisticLockException) {
                        if (attempt < 3) {
                            attempt++
                            delay(75L * attempt)
                        } else {
                            throw e
                        }
                    }
                }
            }
            else -> throw IllegalArgumentException("Unmapped Kafka ingress topic '${record.topic()}'")
        }
    }

    private suspend fun sendToDlq(record: ConsumerRecord<String, String>, error: Exception) {
        val dlqTopic = "${record.topic()}${config.dlqSuffix}"
        val dlqRecord = ProducerRecord(dlqTopic, record.key(), record.value()).apply {
            record.headers().forEach { h -> headers().add(h.key(), h.value()) }
            headers().add("x-error-class", (error::class.simpleName ?: "Exception").toByteArray(StandardCharsets.UTF_8))
            headers().add("x-error-message", (error.message ?: "").take(512).toByteArray(StandardCharsets.UTF_8))
            headers().add("x-original-topic", record.topic().toByteArray(StandardCharsets.UTF_8))
            headers().add("x-original-partition", record.partition().toString().toByteArray(StandardCharsets.UTF_8))
            headers().add("x-original-offset", record.offset().toString().toByteArray(StandardCharsets.UTF_8))
        }
        suspendCancellableCoroutine<Unit> { cont ->
            dlqProducer.send(dlqRecord) { _, ex ->
                if (ex != null) {
                    if (cont.isActive) cont.resumeWithException(ex)
                } else {
                    if (cont.isActive) cont.resume(Unit)
                }
            }
        }
    }

    private fun isDeterministicFailure(e: Exception): Boolean = when (e) {
        is IllegalArgumentException,
        is IllegalStateException,
        is SerializationException,
        is WorkflowNotFoundException,
        is ExecutionNotFoundException,
        is InvalidExecutionStateException,
        is TenantNotFoundException,
        is TenantSuspendedException,
        is SecurityException -> true
        else -> false
    }

    private fun header(record: ConsumerRecord<String, String>, key: String): String? {
        val h = record.headers().lastHeader(key) ?: return null
        return String(h.value(), StandardCharsets.UTF_8).takeIf { it.isNotBlank() }
    }

    fun stop(drainTimeoutMs: Long = 5_000L) {
        if (!running.compareAndSet(true, false)) return
        logger.info("Stopping KafkaIngressWorker")
        runCatching { consumer.wakeup() }
        val current = job
        job = null
        if (current != null) {
            runBlocking { withTimeoutOrNull(drainTimeoutMs) { current.cancelAndJoin() } }
        }
    }

    companion object {
        private val KAFKA_TEXT_MAP_GETTER = object : TextMapGetter<ConsumerRecord<String, String>> {
            override fun keys(carrier: ConsumerRecord<String, String>): Iterable<String> =
                carrier.headers().map { it.key() }

            override fun get(carrier: ConsumerRecord<String, String>?, key: String): String? {
                val h = carrier?.headers()?.lastHeader(key) ?: return null
                return String(h.value(), StandardCharsets.UTF_8)
            }
        }

        fun defaultConsumer(
            config: KafkaIngressConfig,
            securityConfig: KafkaSecurityConfig = KafkaSecurityConfig.fromEnv()
        ): KafkaConsumer<String, String> {
            val props = Properties().apply {
                put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, config.bootstrapServers)
                put(ConsumerConfig.GROUP_ID_CONFIG, config.groupId)
                put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer::class.java.name)
                put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer::class.java.name)
                put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, "false")
                put(ConsumerConfig.MAX_POLL_RECORDS_CONFIG, "50")
                put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, config.autoOffsetReset)
                put(ConsumerConfig.PARTITION_ASSIGNMENT_STRATEGY_CONFIG, CooperativeStickyAssignor::class.java.name)
                securityConfig.applyTo(this)
            }
            return KafkaConsumer(props)
        }
    }
}
