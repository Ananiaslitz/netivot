package com.sec.e2e

import com.github.tomakehurst.wiremock.WireMockServer
import com.github.tomakehurst.wiremock.client.WireMock.aResponse
import com.github.tomakehurst.wiremock.client.WireMock.equalTo
import com.github.tomakehurst.wiremock.client.WireMock.get
import com.github.tomakehurst.wiremock.client.WireMock.matching
import com.github.tomakehurst.wiremock.client.WireMock.post
import com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor
import com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo
import com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig
import com.sec.AppSettings
import com.sec.domain.engine.CompensationEngine
import com.sec.domain.engine.ConditionEvaluator
import com.sec.domain.engine.GraphValidator
import com.sec.domain.engine.SagaEngine
import com.sec.domain.model.EventType
import com.sec.domain.model.Execution
import com.sec.domain.model.ExecutionEvent
import com.sec.domain.model.ExecutionStatus
import com.sec.domain.model.OptimisticLockException
import com.sec.domain.model.UuidV7
import com.sec.infrastructure.http.KtorActionDispatcher
import com.sec.infrastructure.http.WebhookOutboxDispatcher
import com.sec.infrastructure.persistence.DatabaseConfig
import com.sec.infrastructure.persistence.FlywayConfig
import com.sec.infrastructure.persistence.PostgresExecutionRepository
import com.sec.infrastructure.security.AuthConfig
import com.sec.infrastructure.security.JwtVerifier
import com.sec.infrastructure.security.SecRole
import com.sec.infrastructure.yaml.YamlWorkflowLoader
import com.sec.contracts.ExecutionDetailsResponse
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertThrows
import com.sec.contracts.ExecutionSnapshotResponse
import com.sec.contracts.WorkflowSummaryResponse
import com.sec.secModule
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.patch
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import java.util.UUID

@Testcontainers
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class SagaCoordinatorE2ETest {

    companion object {
        @Container
        @JvmStatic
        val postgres = PostgreSQLContainer("postgres:16-alpine").apply {
            withDatabaseName("netivot_test")
            withUsername("sec_test")
            withPassword("sec_test")
        }
    }

    private lateinit var wireMock: WireMockServer
    private val json = Json { ignoreUnknownKeys = true }

    @BeforeAll
    fun setupInfrastructure() {
        if (!postgres.isRunning) postgres.start()
        wireMock = WireMockServer(wireMockConfig().dynamicPort())
        wireMock.start()
    }

    @AfterAll
    fun tearDown() {
        wireMock.stop()
    }

    @BeforeEach
    fun resetStubs() {
        wireMock.resetAll()
        stubDefaultHappyEndpoints()
    }

    private fun testSettings(startWorker: Boolean = false, startReaper: Boolean = false): AppSettings {
        val baseUrl = wireMock.baseUrl()
        return AppSettings(
            dbConfig = DatabaseConfig(
                jdbcUrl = postgres.jdbcUrl,
                username = postgres.username,
                password = postgres.password
            ),
            timeoutPollIntervalMs = 150L,
            reaperPollIntervalMs = 150L,
            reaperStaleThresholdMs = 5_000L,
            envOverrides = mapOf(
                "LEDGER_BASE_URL" to baseUrl,
                "SPI_BASE_URL" to baseUrl,
                "PIX_CORE_BASE_URL" to baseUrl
            ),
            startTimeoutWorker = startWorker,
            startReaperWorker = startReaper
        )
    }

    private fun stubDefaultHappyEndpoints() {
        wireMock.stubFor(
            post(urlEqualTo("/ledger/accounts/validate")).willReturn(
                aResponse().withStatus(200)
                    .withHeader("Content-Type", "application/json")
                    .withBody("""{"account_valid": true}""")
            )
        )
        wireMock.stubFor(
            post(urlEqualTo("/ledger/holds")).willReturn(
                aResponse().withStatus(200)
                    .withHeader("Content-Type", "application/json")
                    .withBody("""{"hold_status": "HELD", "hold_id": "hold-xyz"}""")
            )
        )
        wireMock.stubFor(
            post(urlEqualTo("/ledger/holds/release")).willReturn(
                aResponse().withStatus(200)
                    .withHeader("Content-Type", "application/json")
                    .withBody("""{"hold_released": true}""")
            )
        )
        wireMock.stubFor(
            post(urlEqualTo("/spi/payments")).willReturn(
                aResponse().withStatus(202)
                    .withHeader("Content-Type", "application/json")
                    .withBody("""{"spi_accepted": true}""")
            )
        )
        wireMock.stubFor(
            post(urlEqualTo("/ledger/settlements")).willReturn(
                aResponse().withStatus(200)
                    .withHeader("Content-Type", "application/json")
                    .withBody("""{"settled": true}""")
            )
        )
        wireMock.stubFor(
            post(urlEqualTo("/pix/transactions/lookup")).willReturn(
                aResponse().withStatus(200)
                    .withHeader("Content-Type", "application/json")
                    .withBody("""{"tx_found": true, "remaining_amount": 50.0}""")
            )
        )
    }

    @Test
    fun `pix-cashout happy path passes through async_wait and completes via resume`() = testApplication {
        application {
            secModule(testSettings())
        }

        val idempotencyKey = "idem-${UUID.randomUUID()}"
        val correlationId = "corr-${UUID.randomUUID()}"

        // 1. Start workflow -> pauses at DISPATCH_SPI (202 Accepted)
        val startResponse = client.post("/v1/workflows/pix-cashout/executions") {
            header("Idempotency-Key", idempotencyKey)
            header("X-Correlation-Id", correlationId)
            header("X-Trace-Id", "trace-happy-001")
            contentType(ContentType.Application.Json)
            setBody("""{"amount": 250.0, "pix_key": "user@example.com"}""")
        }
        assertEquals(HttpStatusCode.Accepted, startResponse.status)
        val started = json.decodeFromString(ExecutionSnapshotResponse.serializer(), startResponse.bodyAsText())
        assertEquals(ExecutionStatus.WAITING_ASYNC, started.status)
        assertEquals("DISPATCH_SPI", started.currentState)
        assertEquals(correlationId, started.correlationId)

        // 2. Idempotent replay -> returns 200 OK with same execution_id
        val replayResponse = client.post("/v1/workflows/pix-cashout/executions") {
            header("Idempotency-Key", idempotencyKey)
            contentType(ContentType.Application.Json)
            setBody("""{"amount": 250.0}""")
        }
        assertEquals(HttpStatusCode.OK, replayResponse.status)
        val replayed = json.decodeFromString(ExecutionSnapshotResponse.serializer(), replayResponse.bodyAsText())
        assertEquals(started.executionId, replayed.executionId)

        // 3. Resume via /v1/workflows/resume/{correlationId} with Idempotency-Key
        val resumeIdempotencyKey = "resume-${UUID.randomUUID()}"
        val resumeResponse = client.post("/v1/workflows/resume/$correlationId") {
            header("Idempotency-Key", resumeIdempotencyKey)
            contentType(ContentType.Application.Json)
            setBody("""{"event": "SPI_CONFIRMED", "data": {"end_to_end_id": "E2E-999"}}""")
        }
        assertEquals(HttpStatusCode.OK, resumeResponse.status)
        val completed = json.decodeFromString(ExecutionSnapshotResponse.serializer(), resumeResponse.bodyAsText())
        assertEquals(ExecutionStatus.COMPLETED, completed.status)
        assertEquals("COMPLETED_END", completed.currentState)
        assertTrue(completed.version > started.version)

        // 3b. Duplicate /resume with same Idempotency-Key returns 200 OK without double-processing
        val duplicateResumeResponse = client.post("/v1/workflows/resume/$correlationId") {
            header("Idempotency-Key", resumeIdempotencyKey)
            contentType(ContentType.Application.Json)
            setBody("""{"event": "SPI_CONFIRMED", "data": {"end_to_end_id": "E2E-999"}}""")
        }
        assertEquals(HttpStatusCode.OK, duplicateResumeResponse.status)

        // 4. Query execution & ordered event trail
        val detailsResponse = client.get("/v1/executions/${started.executionId}")
        assertEquals(HttpStatusCode.OK, detailsResponse.status)

        // 5. Resuming an already COMPLETED execution with a new Idempotency-Key returns 409 Conflict
        val conflictResume = client.post("/v1/workflows/resume/$correlationId") {
            header("Idempotency-Key", "new-key-${UUID.randomUUID()}")
            contentType(ContentType.Application.Json)
            setBody("""{"event": "SPI_CONFIRMED"}""")
        }
        assertEquals(HttpStatusCode.Conflict, conflictResume.status)
        val details = json.decodeFromString(ExecutionDetailsResponse.serializer(), detailsResponse.bodyAsText())
        assertEquals(ExecutionStatus.COMPLETED, details.execution.status)
        assertEquals(
            listOf(
                EventType.WORKFLOW_STARTED,
                EventType.STEP_OK,      // VALIDATE_ACCOUNT
                EventType.STEP_OK,      // HOLD_FUNDS
                EventType.STEP_OK,      // DISPATCH_SPI initial action
                EventType.ASYNC_WAITING,// DISPATCH_SPI waiting
                EventType.ASYNC_RESUMED,// DISPATCH_SPI resumed
                EventType.STEP_OK,      // SETTLE_LEDGER
                EventType.WORKFLOW_COMPLETED
            ),
            details.events.map { it.eventType }
        )

        wireMock.verify(
            postRequestedFor(urlEqualTo("/ledger/holds"))
                .withHeader("Idempotency-Key", matching("${started.executionId}:HOLD_FUNDS:v\\d+"))
                .withHeader("X-Trace-Id", equalTo("trace-happy-001"))
                .withHeader("X-Fencing-Token", matching("\\d+"))
        )
    }

    @Test
    fun `pix-cashout timeout in DISPATCH_SPI triggers LIFO compensation to release ledger hold`() = testApplication {
        val settings = testSettings(startWorker = true)
        application {
            secModule(settings)
        }

        val idempotencyKey = "idem-${UUID.randomUUID()}"
        val startResponse = client.post("/v1/workflows/pix-cashout/executions") {
            header("Idempotency-Key", idempotencyKey)
            contentType(ContentType.Application.Json)
            setBody("""{"amount": 500.0, "pix_key": "timeout@example.com"}""")
        }
        assertEquals(HttpStatusCode.Accepted, startResponse.status)
        val started = json.decodeFromString(ExecutionSnapshotResponse.serializer(), startResponse.bodyAsText())
        assertEquals(ExecutionStatus.WAITING_ASYNC, started.status)

        // Force timeout_at into the past so TimeoutSchedulerWorker claims it via FOR UPDATE SKIP LOCKED
        val ds = FlywayConfig.createDataSource(settings.dbConfig)
        ds.use {
            it.connection.use { conn ->
                conn.prepareStatement(
                    "UPDATE workflow_executions SET timeout_at = NOW() - INTERVAL '5 seconds' WHERE id = ?"
                ).use { ps ->
                    ps.setObject(1, UUID.fromString(started.executionId))
                    ps.executeUpdate()
                }
            }
        }

        // Wait for TimeoutSchedulerWorker to process the expired execution
        var finalDetails: ExecutionDetailsResponse? = null
        for (attempt in 1..30) {
            val resp = client.get("/v1/executions/${started.executionId}")
            val details = json.decodeFromString(ExecutionDetailsResponse.serializer(), resp.bodyAsText())
            if (details.execution.status == ExecutionStatus.COMPENSATED) {
                finalDetails = details
                break
            }
            withContext(Dispatchers.Default) { delay(150L) }
        }

        requireNotNull(finalDetails) { "Execution did not reach COMPENSATED status in time" }
        assertEquals(ExecutionStatus.COMPENSATED, finalDetails.execution.status)
        assertTrue(finalDetails.events.any { it.eventType == EventType.TIMED_OUT })
        assertTrue(finalDetails.events.any { it.eventType == EventType.COMPENSATED })

        // Verify LIFO compensation called /ledger/holds/release with exact Idempotency-Key
        wireMock.verify(
            postRequestedFor(urlEqualTo("/ledger/holds/release"))
                .withHeader("Idempotency-Key", equalTo("${started.executionId}:HOLD_FUNDS:compensate"))
                .withHeader("X-Execution-Id", matching(started.executionId))
        )
    }

    @Test
    fun `pix-refund rejects via CEL rule when refund_amount exceeds remaining_amount`() = testApplication {
        application {
            secModule(testSettings())
        }

        val idempotencyKey = "idem-${UUID.randomUUID()}"
        val response = client.post("/v1/workflows/pix-refund/executions") {
            header("Idempotency-Key", idempotencyKey)
            contentType(ContentType.Application.Json)
            setBody("""{"tx_id": "tx-001", "refund_amount": 100.0}""")
        }

        assertEquals(HttpStatusCode.OK, response.status)
        val snapshot = json.decodeFromString(ExecutionSnapshotResponse.serializer(), response.bodyAsText())
        assertEquals(ExecutionStatus.FAILED, snapshot.status)
        assertEquals("REFUND_REJECTED_END", snapshot.currentState)

        // Ensure ledger refund reservation was never called
        wireMock.verify(0, postRequestedFor(urlEqualTo("/ledger/refunds")))
    }

    @Test
    fun `workflows list and prometheus metrics endpoints respond properly`() = testApplication {
        application {
            secModule(testSettings())
        }

        val workflowsResp = client.get("/v1/workflows")
        assertEquals(HttpStatusCode.OK, workflowsResp.status)
        val workflows = json.decodeFromString(
            kotlinx.serialization.builtins.ListSerializer(WorkflowSummaryResponse.serializer()),
            workflowsResp.bodyAsText()
        )
        assertEquals(listOf("pix-cashout", "pix-refund"), workflows.map { it.name })

        val metricsResp = client.get("/metrics")
        assertEquals(HttpStatusCode.OK, metricsResp.status)
        assertTrue(metricsResp.bodyAsText().contains("ktor_http_server_requests"))

        val openApiResp = client.get("/openapi.yaml")
        assertEquals(HttpStatusCode.OK, openApiResp.status)
        assertTrue(openApiResp.bodyAsText().contains("openapi: 3.1.0"))

        val docsResp = client.get("/docs")
        assertEquals(HttpStatusCode.OK, docsResp.status)
        assertTrue(docsResp.bodyAsText().contains("SwaggerUIBundle"))

        val liveResp = client.get("/health/live")
        assertEquals(HttpStatusCode.OK, liveResp.status)
        val readyResp = client.get("/health/ready")
        assertEquals(HttpStatusCode.OK, readyResp.status)
    }

    @Test
    fun `admin console, force compensate, and transactional outbox delivery work end-to-end`() = testApplication {
        wireMock.stubFor(
            post(urlEqualTo("/outbox-webhook")).willReturn(aResponse().withStatus(200))
        )

        val settings = testSettings(startWorker = false, startReaper = false).copy(
            startOutboxWorker = true,
            outboxPollIntervalMs = 100L
        )
        application {
            secModule(
                settings = settings,
                customOutboxDispatcher = WebhookOutboxDispatcher("${wireMock.baseUrl()}/outbox-webhook", allowPrivateUrls = true)
            )
        }

        val adminHtml = client.get("/admin")
        assertEquals(HttpStatusCode.OK, adminHtml.status)
        assertTrue(adminHtml.bodyAsText().contains("Netivot Admin Console"))

        val startResp = client.post("/v1/workflows/pix-cashout/executions") {
            header("Idempotency-Key", "idem-${UUID.randomUUID()}")
            contentType(ContentType.Application.Json)
            setBody("""{"amount": 300.0, "pix_key": "admin@example.com"}""")
        }
        assertEquals(HttpStatusCode.Accepted, startResp.status)
        val started = json.decodeFromString(ExecutionSnapshotResponse.serializer(), startResp.bodyAsText())

        // Admin Force Compensate
        val compResp = client.post("/v1/admin/executions/${started.executionId}/compensate") {
            contentType(ContentType.Application.Json)
            setBody("""{"reason": "Manual operator cancellation"}""")
        }
        assertEquals(HttpStatusCode.OK, compResp.status)
        val compensated = json.decodeFromString(ExecutionSnapshotResponse.serializer(), compResp.bodyAsText())
        assertEquals(ExecutionStatus.COMPENSATED, compensated.status)

        // Wait briefly for OutboxPublisherWorker to deliver CloudEvents 1.0 to WireMock /outbox-webhook
        var outboxDelivered = false
        for (i in 1..20) {
            val requests = wireMock.findAll(postRequestedFor(urlEqualTo("/outbox-webhook")))
            if (requests.isNotEmpty()) {
                val first = requests.first()
                assertTrue(first.getHeader("Content-Type").contains("application/cloudevents+json"))
                assertTrue(first.bodyAsString.contains(""""specversion":"1.0""""))
                assertTrue(first.bodyAsString.contains("dev.netivot.saga."))
                outboxDelivered = true
                break
            }
            withContext(Dispatchers.Default) { delay(100L) }
        }
        assertTrue(outboxDelivered, "Expected OutboxPublisherWorker to deliver events to /outbox-webhook")
    }

    @Test
    fun `JWT RBAC and multi-tenant isolation enforce access boundaries`() = testApplication {
        val secret = "e2e-jwt-secret-key-32-bytes-long!"
        val settings = testSettings().copy(
            authConfig = AuthConfig(enabled = true, jwtSecret = secret, issuer = "netivot-e2e")
        )
        application {
            secModule(settings)
        }

        // 0. Register tenants bank-a and bank-b via Admin API
        val adminToken = JwtVerifier.signForTest("admin", "default", setOf(SecRole.SEC_ADMIN), secret, "netivot-e2e")
        val regA = client.post("/v1/admin/tenants") {
            header("Authorization", "Bearer $adminToken")
            contentType(ContentType.Application.Json)
            setBody("""{"id":"bank-a","name":"Bank A"}""")
        }
        assertEquals(HttpStatusCode.Created, regA.status)
        val regB = client.post("/v1/admin/tenants") {
            header("Authorization", "Bearer $adminToken")
            contentType(ContentType.Application.Json)
            setBody("""{"id":"bank-b","name":"Bank B"}""")
        }
        assertEquals(HttpStatusCode.Created, regB.status)

        // Unregistered tenant -> 404 TENANT_NOT_FOUND
        val ghostToken = JwtVerifier.signForTest("ghost-user", "ghost-bank", setOf(SecRole.SEC_EXECUTOR), secret, "netivot-e2e")
        val ghostResp = client.post("/v1/workflows/pix-cashout/executions") {
            header("Authorization", "Bearer $ghostToken")
            header("Idempotency-Key", "idem-${UUID.randomUUID()}")
            contentType(ContentType.Application.Json)
            setBody("""{"amount": 50.0}""")
        }
        assertEquals(HttpStatusCode.NotFound, ghostResp.status)

        // 1. No token -> 401
        val unauth = client.get("/v1/workflows")
        assertEquals(HttpStatusCode.Unauthorized, unauth.status)

        // 2. Viewer cannot POST -> 403
        val viewerToken = JwtVerifier.signForTest("viewer", "bank-a", setOf(SecRole.SEC_VIEWER), secret, "netivot-e2e")
        val forbidden = client.post("/v1/workflows/pix-cashout/executions") {
            header("Authorization", "Bearer $viewerToken")
            header("Idempotency-Key", "idem-${UUID.randomUUID()}")
            contentType(ContentType.Application.Json)
            setBody("""{"amount": 50.0}""")
        }
        assertEquals(HttpStatusCode.Forbidden, forbidden.status)

        // 3. Executor in bank-a starts execution
        val execAToken = JwtVerifier.signForTest("exec-a", "bank-a", setOf(SecRole.SEC_EXECUTOR), secret, "netivot-e2e")
        val startA = client.post("/v1/workflows/pix-cashout/executions") {
            header("Authorization", "Bearer $execAToken")
            header("Idempotency-Key", "idem-${UUID.randomUUID()}")
            contentType(ContentType.Application.Json)
            setBody("""{"amount": 100.0}""")
        }
        assertEquals(HttpStatusCode.Accepted, startA.status)
        val created = json.decodeFromString(ExecutionSnapshotResponse.serializer(), startA.bodyAsText())
        assertEquals("bank-a", created.tenantId)

        // 4. Viewer in bank-b cannot read bank-a's execution -> 404
        val viewerBToken = JwtVerifier.signForTest("viewer-b", "bank-b", setOf(SecRole.SEC_VIEWER), secret, "netivot-e2e")
        val crossTenant = client.get("/v1/executions/${created.executionId}") {
            header("Authorization", "Bearer $viewerBToken")
        }
        assertEquals(HttpStatusCode.NotFound, crossTenant.status)

        // 5. Same Idempotency-Key AND same X-Correlation-Id in bank-b creates a separate execution (no cross-tenant IDOR or collision)
        val execBToken = JwtVerifier.signForTest("exec-b", "bank-b", setOf(SecRole.SEC_EXECUTOR), secret, "netivot-e2e")
        val sharedIdemKey = "shared-idem-${UUID.randomUUID()}"
        val sharedCorrId = "shared-corr-${UUID.randomUUID()}"
        val startBankA = client.post("/v1/workflows/pix-cashout/executions") {
            header("Authorization", "Bearer $execAToken")
            header("Idempotency-Key", sharedIdemKey)
            header("X-Correlation-Id", sharedCorrId)
            contentType(ContentType.Application.Json)
            setBody("""{"amount": 100.0}""")
        }
        val startBankB = client.post("/v1/workflows/pix-cashout/executions") {
            header("Authorization", "Bearer $execBToken")
            header("Idempotency-Key", sharedIdemKey)
            header("X-Correlation-Id", sharedCorrId)
            contentType(ContentType.Application.Json)
            setBody("""{"amount": 200.0}""")
        }
        assertEquals(HttpStatusCode.Accepted, startBankA.status)
        assertEquals(HttpStatusCode.Accepted, startBankB.status)
        val snapA = json.decodeFromString(ExecutionSnapshotResponse.serializer(), startBankA.bodyAsText())
        val snapB = json.decodeFromString(ExecutionSnapshotResponse.serializer(), startBankB.bodyAsText())
        assertNotEquals(snapA.executionId, snapB.executionId)

        // Cross-tenant X-Tenant-Id header mismatch against JWT -> 403 Forbidden
        val headerMismatch = client.post("/v1/workflows/pix-cashout/executions") {
            header("Authorization", "Bearer $execAToken")
            header("X-Tenant-Id", "bank-b")
            header("Idempotency-Key", "idem-${UUID.randomUUID()}")
            contentType(ContentType.Application.Json)
            setBody("""{"amount": 100.0}""")
        }
        assertEquals(HttpStatusCode.Forbidden, headerMismatch.status)

        // Suspend bank-b -> blocks new executions with 403 TENANT_SUSPENDED
        val suspendB = client.patch("/v1/admin/tenants/bank-b/status") {
            header("Authorization", "Bearer $adminToken")
            contentType(ContentType.Application.Json)
            setBody("""{"status":"SUSPENDED"}""")
        }
        assertEquals(HttpStatusCode.OK, suspendB.status)
        val blockedB = client.post("/v1/workflows/pix-cashout/executions") {
            header("Authorization", "Bearer $execBToken")
            header("Idempotency-Key", "idem-${UUID.randomUUID()}")
            contentType(ContentType.Application.Json)
            setBody("""{"amount": 100.0}""")
        }
        assertEquals(HttpStatusCode.Forbidden, blockedB.status)
    }

    @Test
    fun `optimistic locking rejects stale version updates and PARALLEL state fans out branches`() {
        wireMock.stubFor(
            post(urlEqualTo("/parallel/fraud")).willReturn(
                aResponse().withStatus(200)
                    .withHeader("Content-Type", "application/json")
                    .withBody("""{"fraud_ok": true}""")
            )
        )
        wireMock.stubFor(
            post(urlEqualTo("/parallel/limit")).willReturn(
                aResponse().withStatus(200)
                    .withHeader("Content-Type", "application/json")
                    .withBody("""{"limit_ok": true}""")
            )
        )

        val settings = testSettings()
        val ds = FlywayConfig.createDataSource(settings.dbConfig)
        ds.use {
            FlywayConfig.migrate(it)
            val repo = PostgresExecutionRepository(it)
            val dispatcher = KtorActionDispatcher()
            val comp = CompensationEngine(repo, dispatcher)
            val engine = SagaEngine(repo, dispatcher, ConditionEvaluator(), comp)

            val loader = YamlWorkflowLoader(GraphValidator())
            val parallelDef = loader.parseAndValidate(
                """
                name: parallel-e2e
                version: "1.0.0"
                initial_state: CHECKS
                states:
                  CHECKS:
                    type: parallel
                    branches:
                      - method: POST
                        url: "${wireMock.baseUrl()}/parallel/fraud"
                      - method: POST
                        url: "${wireMock.baseUrl()}/parallel/limit"
                    transitions:
                      - condition: "payload.fraud_ok == true && payload.limit_ok == true"
                        target: DONE
                      - target: COMPENSATE
                  DONE:
                    type: end
                    terminal_status: COMPLETED
                """.trimIndent()
            )

            val now = java.time.Instant.now()
            val execId = UuidV7.generate()
            val exec = Execution(
                id = execId,
                workflowName = "parallel-e2e",
                workflowVersion = "1.0.0",
                idempotencyKey = "par-$execId",
                correlationId = "corr-par-$execId",
                currentState = "CHECKS",
                status = ExecutionStatus.RUNNING,
                contextData = buildJsonObject { put("amount", JsonPrimitive(100.0)) },
                createdAt = now,
                updatedAt = now
            )
            val initEvent = ExecutionEvent(
                id = UuidV7.generate(),
                executionId = execId,
                sequenceNum = 1,
                stateName = "CHECKS",
                eventType = EventType.WORKFLOW_STARTED,
                payload = JsonObject(emptyMap()),
                createdAt = now
            )

            runBlocking {
                val created = repo.create(exec, initEvent)
                val finished = engine.runFromCurrentState(created, parallelDef)
                assertEquals(ExecutionStatus.COMPLETED, finished.status)
                assertEquals(JsonPrimitive(true), finished.contextData["fraud_ok"])
                assertEquals(JsonPrimitive(true), finished.contextData["limit_ok"])

                // Stale version (version = 1) must throw OptimisticLockException
                assertThrows(OptimisticLockException::class.java) {
                    runBlocking {
                        repo.updateAndAppendEvent(
                            execution = created,
                            stateName = "CHECKS",
                            eventType = EventType.STEP_OK,
                            payload = JsonObject(emptyMap())
                        )
                    }
                }
            }
        }
    }

    @Test
    fun `reaper worker recovers stuck RUNNING execution and triggers LIFO compensation`() = testApplication {
        val settings = testSettings(startWorker = false, startReaper = true)
        application {
            secModule(settings)
        }

        val idempotencyKey = "idem-${UUID.randomUUID()}"
        val startResponse = client.post("/v1/workflows/pix-cashout/executions") {
            header("Idempotency-Key", idempotencyKey)
            contentType(ContentType.Application.Json)
            setBody("""{"amount": 750.0, "pix_key": "crash@example.com"}""")
        }
        assertEquals(HttpStatusCode.Accepted, startResponse.status)
        val started = json.decodeFromString(ExecutionSnapshotResponse.serializer(), startResponse.bodyAsText())

        // Simulate a node crash leaving the execution stuck in RUNNING with stale updated_at
        val ds = FlywayConfig.createDataSource(settings.dbConfig)
        ds.use {
            it.connection.use { conn ->
                conn.prepareStatement(
                    """
                    UPDATE workflow_executions
                    SET status = 'RUNNING', timeout_at = NULL, updated_at = NOW() - INTERVAL '10 seconds'
                    WHERE id = ?
                    """.trimIndent()
                ).use { ps ->
                    ps.setObject(1, UUID.fromString(started.executionId))
                    ps.executeUpdate()
                }
            }
        }

        var recovered: ExecutionDetailsResponse? = null
        for (attempt in 1..30) {
            val resp = client.get("/v1/executions/${started.executionId}")
            val details = json.decodeFromString(ExecutionDetailsResponse.serializer(), resp.bodyAsText())
            if (details.execution.status == ExecutionStatus.COMPENSATED) {
                recovered = details
                break
            }
            withContext(Dispatchers.Default) { delay(150L) }
        }

        requireNotNull(recovered) { "ReaperWorker did not recover stuck execution in time" }
        assertEquals(ExecutionStatus.COMPENSATED, recovered.execution.status)
        wireMock.verify(
            postRequestedFor(urlEqualTo("/ledger/holds/release"))
                .withHeader("Idempotency-Key", equalTo("${started.executionId}:HOLD_FUNDS:compensate"))
        )
    }

    @Test
    fun `OIDC RS256 JWKS endpoint authenticates and enforces audience E2E`() = testApplication {
        val keyPair = java.security.KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val rsaPub = keyPair.public as java.security.interfaces.RSAPublicKey
        val encoder = java.util.Base64.getUrlEncoder().withoutPadding()
        val nB64 = encoder.encodeToString(rsaPub.modulus.toByteArray().dropWhile { it == 0.toByte() }.toByteArray())
        val eB64 = encoder.encodeToString(rsaPub.publicExponent.toByteArray().dropWhile { it == 0.toByte() }.toByteArray())

        wireMock.stubFor(
            get(urlEqualTo("/.well-known/jwks.json")).willReturn(
                aResponse().withStatus(200)
                    .withHeader("Content-Type", "application/json")
                    .withBody("""{"keys":[{"kty":"RSA","kid":"oidc-key-1","use":"sig","alg":"RS256","n":"$nB64","e":"$eB64"}]}""")
            )
        )

        val settings = testSettings().copy(
            authConfig = AuthConfig(
                enabled = true,
                jwksUrl = "${wireMock.baseUrl()}/.well-known/jwks.json",
                issuer = "https://idp.example.com",
                audience = "netivot"
            )
        )
        application {
            secModule(settings)
        }

        val adminRsaToken = JwtVerifier.signRsaForTest(
            subject = "admin-oidc",
            tenantId = "default",
            roles = setOf(SecRole.SEC_ADMIN),
            privateKey = keyPair.private,
            kid = "oidc-key-1",
            issuer = "https://idp.example.com",
            audience = "netivot"
        )
        val regOidc = client.post("/v1/admin/tenants") {
            header("Authorization", "Bearer $adminRsaToken")
            contentType(ContentType.Application.Json)
            setBody("""{"id":"oidc-tenant","name":"OIDC Tenant"}""")
        }
        assertEquals(HttpStatusCode.Created, regOidc.status)

        val validToken = JwtVerifier.signRsaForTest(
            subject = "svc-pix",
            tenantId = "oidc-tenant",
            roles = setOf(SecRole.SEC_EXECUTOR),
            privateKey = keyPair.private,
            kid = "oidc-key-1",
            issuer = "https://idp.example.com",
            audience = "netivot"
        )

        val resp = client.post("/v1/workflows/pix-cashout/executions") {
            header("Authorization", "Bearer $validToken")
            header("Idempotency-Key", "oidc-${UUID.randomUUID()}")
            contentType(ContentType.Application.Json)
            setBody("""{"amount": 100.0}""")
        }
        assertEquals(HttpStatusCode.Accepted, resp.status)
        val snap = json.decodeFromString(ExecutionSnapshotResponse.serializer(), resp.bodyAsText())
        assertEquals("oidc-tenant", snap.tenantId)
    }

    @Test
    fun `blank tenant_id JWT is rejected with 401 and AUTO_PROVISION handles 20 concurrent requests`() = testApplication {
        val secret = "e2e-jwt-secret-key-32-bytes-long!"
        val settings = testSettings().copy(
            authConfig = AuthConfig(enabled = true, jwtSecret = secret, issuer = "netivot-e2e"),
            tenancyMode = com.sec.domain.model.TenancyMode.AUTO_PROVISION
        )
        application {
            secModule(settings)
        }

        // 1. Blank tenant_id claim in JWT -> 401 Unauthorized
        val blankTenantToken = JwtVerifier.signForTest("user", "", setOf(SecRole.SEC_EXECUTOR), secret, "netivot-e2e")
        val blankResp = client.post("/v1/workflows/pix-cashout/executions") {
            header("Authorization", "Bearer $blankTenantToken")
            header("Idempotency-Key", "idem-${UUID.randomUUID()}")
            contentType(ContentType.Application.Json)
            setBody("""{"amount": 100.0}""")
        }
        assertEquals(HttpStatusCode.Unauthorized, blankResp.status)

        // 2. 20 concurrent coroutines auto-provisioning the same new tenant -> all 202, 1 tenant row
        val concurrentTenant = "coop-concurrent-${UUID.randomUUID().toString().take(8)}"
        val execToken = JwtVerifier.signForTest("coop-exec", concurrentTenant, setOf(SecRole.SEC_EXECUTOR), secret, "netivot-e2e")
        val statuses = coroutineScope {
            (1..20).map { idx ->
                async {
                    client.post("/v1/workflows/pix-cashout/executions") {
                        header("Authorization", "Bearer $execToken")
                        header("Idempotency-Key", "conc-$idx-${UUID.randomUUID()}")
                        contentType(ContentType.Application.Json)
                        setBody("""{"amount": 50.0}""")
                    }.status
                }
            }.awaitAll()
        }
        assertTrue(statuses.all { it == HttpStatusCode.Accepted }, "Expected all 202 Accepted, got: $statuses")

        val adminToken = JwtVerifier.signForTest("admin", "default", setOf(SecRole.SEC_ADMIN), secret, "netivot-e2e")
        val tenantGet = client.get("/v1/admin/tenants/$concurrentTenant") {
            header("Authorization", "Bearer $adminToken")
        }
        assertEquals(HttpStatusCode.OK, tenantGet.status)
    }

    @Test
    fun `feature flags are injected into execution context_data and WORKFLOW_STARTED audit trail`() = testApplication {
        val settings = testSettings()
        application { secModule(settings) }

        val putFlag = client.put("/v1/admin/flags/fraud_v2") {
            contentType(ContentType.Application.Json)
            setBody("""{"tenant_id":"default","enabled":true,"value":true,"description":"Enable fraud v2"}""")
        }
        assertEquals(HttpStatusCode.OK, putFlag.status)

        val putRollout = client.put("/v1/admin/rollouts/pix-cashout") {
            contentType(ContentType.Application.Json)
            setBody("""{"tenant_id":"default","target_version":"1.0.0","percentage":100,"enabled":true}""")
        }
        assertEquals(HttpStatusCode.OK, putRollout.status)

        val startResp = client.post("/v1/workflows/pix-cashout/executions") {
            header("Idempotency-Key", "flag-idem-${UUID.randomUUID()}")
            contentType(ContentType.Application.Json)
            setBody("""{"amount": 100.0}""")
        }
        assertEquals(HttpStatusCode.Accepted, startResp.status)
        val snap = json.decodeFromString(ExecutionSnapshotResponse.serializer(), startResp.bodyAsText())
        val flagsObj = snap.contextData["_flags"] as? JsonObject
        assertTrue(flagsObj != null, "Expected _flags snapshot in contextData")
        assertEquals("true", flagsObj!!["fraud_v2"].toString())

        // Deterministic dry-run evaluation with CEL rule + stickiness_key
        val putDetFlag = client.put("/v1/admin/flags/scoring_tier") {
            contentType(ContentType.Application.Json)
            setBody(
                """
                {
                  "tenant_id": "default",
                  "enabled": true,
                  "value": "standard",
                  "rollout_percentage": 100,
                  "salt": "s-e2e",
                  "stickiness_key": "payload.account_id",
                  "variants": [
                    {"name": "control", "value": "v1", "weight": 50},
                    {"name": "challenger", "value": "v2", "weight": 50}
                  ],
                  "rules": [
                    {"condition": "payload.vip == true", "value": "vip_fast"}
                  ]
                }
                """.trimIndent()
            )
        }
        assertEquals(HttpStatusCode.OK, putDetFlag.status)

        val evalVip = client.post("/v1/admin/flags/scoring_tier/evaluate") {
            contentType(ContentType.Application.Json)
            setBody("""{"tenant_id":"default","correlation_id":"c-1","payload":{"vip":true,"account_id":"acc-9"}}""")
        }
        assertEquals(HttpStatusCode.OK, evalVip.status)
        assertTrue(evalVip.bodyAsText().contains("RULE_MATCH"))
        assertTrue(evalVip.bodyAsText().contains("vip_fast"))

        // Start execution hitting A/B/n variant bucketing -> _flag_variants + Prometheus metric
        val startAb = client.post("/v1/workflows/pix-cashout/executions") {
            header("Idempotency-Key", "ab-idem-${UUID.randomUUID()}")
            contentType(ContentType.Application.Json)
            setBody("""{"amount": 100.0, "vip": false, "account_id": "acc-42"}""")
        }
        assertEquals(HttpStatusCode.Accepted, startAb.status)
        val abSnap = json.decodeFromString(ExecutionSnapshotResponse.serializer(), startAb.bodyAsText())
        val variantsObj = abSnap.contextData["_flag_variants"] as? JsonObject
        assertTrue(variantsObj != null && variantsObj.containsKey("scoring_tier"), "Expected _flag_variants in contextData")

        val metricsBody = client.get("/metrics").bodyAsText()
        assertTrue(metricsBody.contains("netivot_flag_evaluations_total"), "Expected netivot_flag_evaluations_total metric")

        // Cleanup flags/rollouts so shared Testcontainers DB remains clean for sibling tests
        client.delete("/v1/admin/rollouts/pix-cashout?tenant=default")
        client.delete("/v1/admin/flags/fraud_v2?tenant=default")
        client.delete("/v1/admin/flags/scoring_tier?tenant=default")
    }

    @Test
    fun `dlq replay and partitioned admin audit trail work end-to-end`() = testApplication {
        application {
            secModule(testSettings())
        }

        // Trigger a force-compensate to produce an audited admin action in partitioned admin_audit_log
        val startResp = client.post("/v1/workflows/pix-cashout/executions") {
            header("Idempotency-Key", "audit-idem-${UUID.randomUUID()}")
            contentType(ContentType.Application.Json)
            setBody("""{"amount": 55.0, "pix_key": "audit@netivot.io"}""")
        }
        assertEquals(HttpStatusCode.Accepted, startResp.status)
        val started = json.decodeFromString(ExecutionSnapshotResponse.serializer(), startResp.bodyAsText())

        val compResp = client.post("/v1/admin/executions/${started.executionId}/compensate") {
            contentType(ContentType.Application.Json)
            setBody("""{"reason": "Audit verification"}""")
        }
        assertEquals(HttpStatusCode.OK, compResp.status)

        val dlqResp = client.get("/v1/admin/outbox/dlq")
        assertEquals(HttpStatusCode.OK, dlqResp.status)

        val replayResp = client.post("/v1/admin/outbox/dlq/replay")
        assertEquals(HttpStatusCode.OK, replayResp.status)
        assertTrue(replayResp.bodyAsText().contains("replayed"))

        val auditResp = client.get("/v1/admin/audit?limit=10")
        assertEquals(HttpStatusCode.OK, auditResp.status)
        val auditBody = auditResp.bodyAsText()
        assertTrue(auditBody.contains("FORCE_COMPENSATE"))
        assertTrue(auditBody.contains("REPLAY_OUTBOX_DLQ"))

        val asyncApiSpec = client.get("/asyncapi.yaml")
        assertEquals(HttpStatusCode.OK, asyncApiSpec.status)
        assertTrue(asyncApiSpec.bodyAsText().contains("asyncapi: 3.0.0"))

        val asyncApiHtml = client.get("/asyncapi")
        assertEquals(HttpStatusCode.OK, asyncApiHtml.status)
        assertTrue(asyncApiHtml.bodyAsText().contains("Netivot AsyncAPI Docs"))
    }
}
