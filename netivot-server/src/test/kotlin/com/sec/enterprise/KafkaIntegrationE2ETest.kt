package com.sec.enterprise

import com.github.tomakehurst.wiremock.WireMockServer
import com.github.tomakehurst.wiremock.client.WireMock.aResponse
import com.github.tomakehurst.wiremock.client.WireMock.post
import com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo
import com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig
import com.sec.AppSettings
import com.sec.contracts.ExecutionDetailsResponse
import com.sec.domain.model.ExecutionStatus
import com.sec.infrastructure.kafka.KafkaIngressConfig
import com.sec.infrastructure.kafka.KafkaOutboxDispatcher
import com.sec.infrastructure.persistence.DatabaseConfig
import com.sec.secModule
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import org.apache.kafka.clients.admin.AdminClient
import org.apache.kafka.clients.admin.AdminClientConfig
import org.apache.kafka.clients.admin.NewTopic
import org.apache.kafka.clients.consumer.ConsumerConfig
import org.apache.kafka.clients.consumer.KafkaConsumer
import org.apache.kafka.clients.producer.ProducerRecord
import org.apache.kafka.common.serialization.StringDeserializer
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.testcontainers.containers.KafkaContainer
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.utility.DockerImageName
import java.nio.charset.StandardCharsets
import java.time.Duration
import java.util.Properties
import java.util.UUID

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class KafkaIntegrationE2ETest {

    private val postgres = PostgreSQLContainer("postgres:16-alpine").apply {
        withDatabaseName("netivot_kafka_test")
        withUsername("sec_user")
        withPassword("sec_password")
    }

    private val kafka = KafkaContainer(DockerImageName.parse("confluentinc/cp-kafka:7.7.1")).withKraft()
    private lateinit var wireMock: WireMockServer
    private val json = Json { ignoreUnknownKeys = true }

    @BeforeAll
    fun setup() {
        postgres.start()
        kafka.start()
        wireMock = WireMockServer(wireMockConfig().dynamicPort())
        wireMock.start()

        wireMock.stubFor(
            post(urlEqualTo("/ledger/accounts/validate"))
                .willReturn(aResponse().withStatus(200).withHeader("Content-Type", "application/json").withBody("""{"account_valid":true}"""))
        )
        wireMock.stubFor(
            post(urlEqualTo("/ledger/holds"))
                .willReturn(aResponse().withStatus(200).withHeader("Content-Type", "application/json").withBody("""{"hold_status":"HELD"}"""))
        )
        wireMock.stubFor(
            post(urlEqualTo("/spi/payments"))
                .willReturn(aResponse().withStatus(202).withHeader("Content-Type", "application/json").withBody("""{"spi_tx":"s-k1"}"""))
        )
        wireMock.stubFor(
            post(urlEqualTo("/ledger/settlements"))
                .willReturn(aResponse().withStatus(200).withHeader("Content-Type", "application/json").withBody("""{"settled":true}"""))
        )

        AdminClient.create(mapOf(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG to kafka.bootstrapServers)).use { admin ->
            admin.createTopics(
                listOf(
                    NewTopic("netivot.workflow.start", 1, 1),
                    NewTopic("netivot.workflow.resume", 1, 1),
                    NewTopic("netivot.saga.events", 1, 1),
                    NewTopic("netivot.workflow.start.dlq", 1, 1)
                )
            ).all().get()
        }
    }

    @AfterAll
    fun teardown() {
        wireMock.stop()
        kafka.stop()
        postgres.stop()
    }

    @Test
    fun `kafka start trigger, outbox relay, async resume, and poison pill DLQ work end-to-end`() = testApplication {
        val baseUrl = wireMock.baseUrl()
        val settings = AppSettings(
            dbConfig = DatabaseConfig(postgres.jdbcUrl, postgres.username, postgres.password),
            envOverrides = mapOf(
                "LEDGER_BASE_URL" to baseUrl,
                "SPI_BASE_URL" to baseUrl,
                "PIX_CORE_BASE_URL" to baseUrl
            ),
            startTimeoutWorker = false,
            startReaperWorker = false,
            startOutboxWorker = true,
            outboxPollIntervalMs = 150L,
            kafkaBootstrapServers = kafka.bootstrapServers,
            kafkaOutboxTopic = "netivot.saga.events",
            kafkaIngressEnabled = true,
            kafkaIngressConfig = KafkaIngressConfig(
                bootstrapServers = kafka.bootstrapServers,
                groupId = "netivot-e2e-${UUID.randomUUID()}",
                pollTimeoutMs = 100L
            )
        )

        application {
            secModule(settings)
        }

        // Trigger Ktor test application startup before producing Kafka messages
        val health = client.get("/health/live")
        assertEquals(HttpStatusCode.OK, health.status)

        val corrId = "kafka-corr-${UUID.randomUUID()}"
        val producer = KafkaOutboxDispatcher.defaultProducer(kafka.bootstrapServers)
        producer.use { p ->
            // 1. Poison pill -> must be routed to DLQ without blocking partition
            p.send(ProducerRecord("netivot.workflow.start", "bad-key", "{not-valid-json")).get()

            // 2. Valid workflow start via Kafka
            val startMsg = """
                {
                  "workflow": "pix-cashout",
                  "tenant_id": "default",
                  "idempotency_key": "k-start-$corrId",
                  "correlation_id": "$corrId",
                  "payload": {
                    "account_id": "acc-kafka-1",
                    "amount": 99.5,
                    "pix_key": "kafka@netivot.io"
                  }
                }
            """.trimIndent()
            p.send(ProducerRecord("netivot.workflow.start", corrId, startMsg)).get()
        }

        // Wait for execution to be created and reach WAITING_ASYNC
        var executionId: String? = null
        for (i in 1..60) {
            val res = client.get("/v1/admin/executions?query=$corrId")
            if (res.status == HttpStatusCode.OK && res.bodyAsText().contains(corrId)) {
                val list = json.decodeFromString<List<com.sec.contracts.ExecutionSnapshotResponse>>(res.bodyAsText())
                val match = list.firstOrNull { it.correlationId == corrId }
                if (match != null && match.status == ExecutionStatus.WAITING_ASYNC) {
                    executionId = match.executionId
                    break
                }
            }
            withContext(Dispatchers.Default) { delay(150L) }
        }
        assertTrue(executionId != null, "Expected Kafka start message to create WAITING_ASYNC execution")

        // 3. Resume via Kafka
        KafkaOutboxDispatcher.defaultProducer(kafka.bootstrapServers).use { p ->
            val resumeMsg = """
                {
                  "correlation_id": "$corrId",
                  "event": "SPI_CONFIRMED",
                  "tenant_id": "default",
                  "idempotency_key": "k-resume-$corrId",
                  "data": { "end_to_end_id": "E2E-KAFKA-1" }
                }
            """.trimIndent()
            p.send(ProducerRecord("netivot.workflow.resume", corrId, resumeMsg)).get()
        }

        // Wait for COMPLETED
        var completed = false
        for (i in 1..60) {
            val det = client.get("/v1/executions/$executionId")
            if (det.status == HttpStatusCode.OK) {
                val parsed = json.decodeFromString(ExecutionDetailsResponse.serializer(), det.bodyAsText())
                if (parsed.execution.status == ExecutionStatus.COMPLETED) {
                    completed = true
                    break
                }
            }
            withContext(Dispatchers.Default) { delay(150L) }
        }
        assertTrue(completed, "Expected Kafka resume message to complete saga")

        // 4. Verify Outbox CloudEvent in netivot.saga.events AND Poison Pill in netivot.workflow.start.dlq
        val consumerProps = Properties().apply {
            put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.bootstrapServers)
            put(ConsumerConfig.GROUP_ID_CONFIG, "verify-${UUID.randomUUID()}")
            put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer::class.java.name)
            put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer::class.java.name)
            put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest")
        }
        KafkaConsumer<String, String>(consumerProps).use { c ->
            c.subscribe(listOf("netivot.saga.events", "netivot.workflow.start.dlq"))
            var sawOutbox = false
            var sawDlq = false
            val deadline = System.currentTimeMillis() + 10_000L
            while (System.currentTimeMillis() < deadline && (!sawOutbox || !sawDlq)) {
                val recs = c.poll(Duration.ofMillis(200))
                for (r in recs) {
                    if (r.topic() == "netivot.saga.events" && r.key() == executionId) {
                        val ceSpec = r.headers().lastHeader("ce_specversion")?.value()?.toString(StandardCharsets.UTF_8)
                        if (ceSpec == "1.0" && r.value().contains("dev.netivot.saga.")) {
                            sawOutbox = true
                        }
                    }
                    if (r.topic() == "netivot.workflow.start.dlq" && r.key() == "bad-key") {
                        val errClass = r.headers().lastHeader("x-error-class")?.value()?.toString(StandardCharsets.UTF_8)
                        if (!errClass.isNullOrBlank()) {
                            sawDlq = true
                        }
                    }
                }
            }
            assertTrue(sawOutbox, "Expected CloudEvents 1.0 message in netivot.saga.events")
            assertTrue(sawDlq, "Expected poison pill routed to netivot.workflow.start.dlq with x-error-class")
        }
    }
}
