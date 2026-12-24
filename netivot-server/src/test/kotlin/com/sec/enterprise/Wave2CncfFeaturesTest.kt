package com.sec.enterprise

import com.sec.application.usecase.FeatureFlagUseCase
import com.sec.application.usecase.ResumeAsyncWorkflowUseCase
import com.sec.application.usecase.StartWorkflowUseCase
import com.sec.domain.engine.CompensationEngine
import com.sec.domain.engine.ConditionEvaluator
import com.sec.domain.engine.SagaEngine
import com.sec.domain.model.Execution
import com.sec.domain.model.ExecutionEvent
import com.sec.domain.model.ExecutionStatus
import com.sec.domain.model.FeatureFlag
import com.sec.domain.model.FeatureFlagOverride
import com.sec.domain.model.FlagVariant
import com.sec.domain.model.WorkflowDefinition
import com.sec.domain.model.WorkflowRollout
import com.sec.domain.port.ActionDispatcherPort
import com.sec.domain.port.ActionResult
import com.sec.domain.port.DefinitionRepository
import com.sec.domain.port.ExecutionRepository
import com.sec.domain.port.FeatureFlagRepository
import com.sec.domain.port.PolicyInput
import com.sec.domain.port.RolloutRepository
import com.sec.infrastructure.flags.NetivotOpenFeatureProvider
import com.sec.infrastructure.security.OpaPolicyEvaluator
import com.sec.infrastructure.security.SpiffeSslContextFactory
import com.sec.infrastructure.yaml.GitOpsWorkflowWatcher
import com.sec.infrastructure.yaml.YamlWorkflowLoader
import com.sec.interfaces.grpc.GrpcStartRequest
import com.sec.interfaces.grpc.NetivotGrpcServer
import com.sec.interfaces.grpc.NetivotGrpcService
import dev.openfeature.sdk.ImmutableContext
import dev.openfeature.sdk.OpenFeatureAPI
import dev.openfeature.sdk.Value
import io.grpc.ManagedChannelBuilder
import io.grpc.health.v1.HealthCheckRequest
import io.grpc.health.v1.HealthCheckResponse
import io.grpc.health.v1.HealthGrpc
import io.grpc.stub.ClientCalls
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Path
import java.time.Instant
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

class Wave2CncfFeaturesTest {

    @Test
    fun `GitOpsWorkflowWatcher loads valid YAML and safely ignores broken YAML`(@TempDir tempDir: Path) = runBlocking {
        val defRepo = InMemoryDefRepo()
        val watcher = GitOpsWorkflowWatcher(tempDir.toAbsolutePath().toString(), YamlWorkflowLoader(), defRepo)

        val validFile = File(tempDir.toFile(), "gitops-demo.yml")
        validFile.writeText(
            """
            name: gitops-demo
            version: "1.0.0"
            initial_state: DONE
            states:
              DONE:
                type: end
                terminal_status: COMPLETED
            """.trimIndent()
        )
        assertEquals(1, watcher.syncOnce())
        assertNotNull(defRepo.findLatest("gitops-demo"))

        val invalidFile = File(tempDir.toFile(), "broken.yml")
        invalidFile.writeText("not: valid: workflow")
        assertEquals(0, watcher.syncOnce())
    }

    @Test
    fun `NetivotOpenFeatureProvider evaluates boolean and string variant flags via OpenFeature SDK`() {
        val flagRepo = InMemoryFlagRepo()
        val rolloutRepo = InMemoryRolloutRepo()
        val defRepo = InMemoryDefRepo()
        runBlocking {
            flagRepo.upsertFlag(
                FeatureFlag(
                    name = "new_checkout",
                    defaultValue = JsonPrimitive(true),
                    enabled = true
                )
            )
            flagRepo.upsertFlag(
                FeatureFlag(
                    name = "scoring_algo",
                    defaultValue = JsonPrimitive("v1"),
                    enabled = true,
                    variants = listOf(FlagVariant("v2", JsonPrimitive("v2"), 100))
                )
            )
        }
        val useCase = FeatureFlagUseCase(flagRepo, rolloutRepo, defRepo, ConditionEvaluator())
        val api = OpenFeatureAPI.getInstance()
        api.setProviderAndWait(NetivotOpenFeatureProvider(useCase))
        val client = api.client

        val ctx = ImmutableContext("corr-of-1", mapOf("tenant_id" to Value("default")))
        val boolEval = client.getBooleanDetails("new_checkout", false, ctx)
        assertTrue(boolEval.value)

        val strEval = client.getStringDetails("scoring_algo", "v1", ctx)
        assertEquals("v2", strEval.value)
        assertEquals("v2", strEval.variant)
    }

    @Test
    fun `OpaPolicyEvaluator evaluates allow, deny, and fail-closed on OPA errors`() = runBlocking {
        var nextStatus = HttpStatusCode.OK
        var nextBody = """{"result":true}"""
        val mockClient = HttpClient(MockEngine {
            respond(nextBody, nextStatus, headersOf(HttpHeaders.ContentType, "application/json"))
        })
        val evaluator = OpaPolicyEvaluator("http://opa.local:8181", httpClient = mockClient, failOpen = false)
        val input = PolicyInput("alice", "bank-a", "FORCE_COMPENSATE", "exec:1", setOf("SEC_ADMIN"))

        assertTrue(evaluator.evaluate(input).allowed)

        nextBody = """{"result":false}"""
        val denied = evaluator.evaluate(input)
        assertFalse(denied.allowed)

        nextStatus = HttpStatusCode.InternalServerError
        nextBody = "error"
        assertFalse(evaluator.evaluate(input).allowed)
    }

    @Test
    fun `NetivotGrpcServer serves grpc health check and StartExecution unary RPC`() {
        val defRepo = InMemoryDefRepo().apply {
            val def = YamlWorkflowLoader().parseAndValidate(
                """
                name: grpc-demo
                version: "1.0.0"
                initial_state: FINISH
                states:
                  FINISH:
                    type: end
                    terminal_status: COMPLETED
                """.trimIndent()
            )
            runBlocking { upsertAndVerify(def) }
        }
        val execRepo = InMemoryExecRepo()
        val dispatcher = ActionDispatcherPort { _, _, _, _, _, _ -> ActionResult.Success(200, JsonObject(emptyMap())) }
        val cond = ConditionEvaluator()
        val saga = SagaEngine(execRepo, dispatcher, cond, CompensationEngine(execRepo, dispatcher))
        val startUc = StartWorkflowUseCase(defRepo, execRepo, saga)
        val resumeUc = ResumeAsyncWorkflowUseCase(defRepo, execRepo, saga)

        val grpcServer = NetivotGrpcServer(0, NetivotGrpcService(startUc, resumeUc, execRepo))
        val port = grpcServer.start()
        val channel = ManagedChannelBuilder.forAddress("127.0.0.1", port).usePlaintext().build()
        try {
            val health = HealthGrpc.newBlockingStub(channel).check(HealthCheckRequest.getDefaultInstance())
            assertEquals(HealthCheckResponse.ServingStatus.SERVING, health.status)

            val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
            val reqJson = json.encodeToString(
                GrpcStartRequest.serializer(),
                GrpcStartRequest(workflowName = "grpc-demo", idempotencyKey = "grpc-idem-1")
            )
            val respJson = ClientCalls.blockingUnaryCall(
                channel,
                NetivotGrpcService.START_METHOD,
                io.grpc.CallOptions.DEFAULT,
                reqJson
            )
            assertTrue(respJson.contains("COMPLETED"))
        } finally {
            channel.shutdownNow().awaitTermination(3, TimeUnit.SECONDS)
            grpcServer.stop()
        }
    }

    @Test
    fun `SpiffeSslContextFactory loads X509 SVID PEM and trust bundle into TLSv1_3 SSLContext`() {
        // Generate ephemeral EC keypair + self-signed cert via keytool in temp file or Bouncy? Use keytool from JDK!
        val tmpDir = java.nio.file.Files.createTempDirectory("spiffe-test").toFile()
        try {
            val p12 = File(tmpDir, "svid.p12")
            val proc = ProcessBuilder(
                "keytool", "-genkeypair", "-alias", "svid", "-keyalg", "EC", "-groupname", "secp256r1",
                "-dname", "CN=netivot.default.svc,O=SPIFFE", "-validity", "1",
                "-storetype", "PKCS12", "-keystore", p12.absolutePath, "-storepass", "changeit"
            ).redirectErrorStream(true).start()
            assertEquals(0, proc.waitFor(), "keytool failed: ${proc.inputStream.bufferedReader().readText()}")

            val ks = java.security.KeyStore.getInstance("PKCS12").apply {
                p12.inputStream().use { load(it, "changeit".toCharArray()) }
            }
            val cert = ks.getCertificate("svid")
            val key = ks.getKey("svid", "changeit".toCharArray())
            val certPem = "-----BEGIN CERTIFICATE-----\n${Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(cert.encoded)}\n-----END CERTIFICATE-----"
            val keyPem = "-----BEGIN PRIVATE KEY-----\n${Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(key.encoded)}\n-----END PRIVATE KEY-----"

            val sslCtx = SpiffeSslContextFactory.fromPemStrings(certPem, keyPem, certPem)
            assertEquals("TLSv1.3", sslCtx.protocol)
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    private class InMemoryDefRepo : DefinitionRepository {
        private val map = ConcurrentHashMap<String, WorkflowDefinition>()
        override suspend fun loadPersistedVersions(parser: (String) -> WorkflowDefinition) {}
        override suspend fun upsertAndVerify(definition: WorkflowDefinition) {
            map["${definition.name}:${definition.version}"] = definition
        }
        override suspend fun findLatest(name: String): WorkflowDefinition? =
            map.values.filter { it.name == name }.maxByOrNull { it.version }
        override suspend fun findByNameAndVersion(name: String, version: String): WorkflowDefinition? =
            map["$name:$version"]
        override suspend fun findAllLatest(): List<WorkflowDefinition> =
            map.values.groupBy { it.name }.values.mapNotNull { it.maxByOrNull { d -> d.version } }
    }

    private class InMemoryExecRepo : ExecutionRepository {
        private val execs = ConcurrentHashMap<UUID, Execution>()
        private val events = ConcurrentHashMap<UUID, MutableList<ExecutionEvent>>()
        override suspend fun findById(id: UUID): Execution? = execs[id]
        override suspend fun findByIdempotencyKey(tenantId: String, idempotencyKey: String): Execution? =
            execs.values.firstOrNull { it.tenantId == tenantId && it.idempotencyKey == idempotencyKey }
        override suspend fun findByCorrelationId(tenantId: String, correlationId: String): Execution? =
            execs.values.firstOrNull { it.tenantId == tenantId && it.correlationId == correlationId }
        override suspend fun create(execution: Execution, initialEvent: ExecutionEvent): Execution {
            execs[execution.id] = execution
            events.computeIfAbsent(execution.id) { mutableListOf() }.add(initialEvent)
            return execution
        }
        override suspend fun updateAndAppendEvent(execution: Execution, stateName: String, eventType: com.sec.domain.model.EventType, payload: JsonObject, nextSequenceNum: Int?): Execution {
            val updated = execution.copy(version = execution.version + 1)
            execs[updated.id] = updated
            val list = events.computeIfAbsent(updated.id) { mutableListOf() }
            list.add(ExecutionEvent(UUID.randomUUID(), updated.id, nextSequenceNum ?: (list.size + 1), stateName, eventType, payload, Instant.now()))
            return updated
        }
        override suspend fun appendEventOnly(executionId: UUID, stateName: String, eventType: com.sec.domain.model.EventType, payload: JsonObject) {
            val list = events.computeIfAbsent(executionId) { mutableListOf() }
            list.add(ExecutionEvent(UUID.randomUUID(), executionId, list.size + 1, stateName, eventType, payload, Instant.now()))
        }
        override suspend fun findEvents(executionId: UUID): List<ExecutionEvent> = events[executionId]?.toList() ?: emptyList()
        override suspend fun findStepOkEventsDesc(executionId: UUID): List<ExecutionEvent> = findEvents(executionId).reversed()
        override suspend fun claimExpiredWaitingAsync(limit: Int): List<Execution> = emptyList()
        override suspend fun claimStuckExecutions(staleThresholdMs: Long, limit: Int): List<Execution> = emptyList()
        override suspend fun resumeWithIdempotency(tenantId: String, correlationId: String, idempotencyKey: String?, expectedStatus: ExecutionStatus): Execution? = null
        override suspend fun deleteExpiredTerminalExecutions(retentionDays: Int, batchSize: Int): Int = 0
        override suspend fun listExecutions(status: ExecutionStatus?, workflowName: String?, tenantId: String?, query: String?, limit: Int, offset: Int): List<Execution> = emptyList()
        override suspend fun countByStatus(workflowName: String?, tenantId: String?): Map<ExecutionStatus, Long> = emptyMap()
    }

    private class InMemoryFlagRepo : FeatureFlagRepository {
        private val flags = ConcurrentHashMap<String, FeatureFlag>()
        private val overrides = ConcurrentHashMap<String, FeatureFlagOverride>()
        override suspend fun findFlag(name: String): FeatureFlag? = flags[name]
        override suspend fun listFlags(): List<FeatureFlag> = flags.values.toList()
        override suspend fun upsertFlag(flag: FeatureFlag): FeatureFlag { flags[flag.name] = flag; return flag }
        override suspend fun deleteFlag(name: String): Boolean = flags.remove(name) != null
        override suspend fun findOverride(flagName: String, tenantId: String): FeatureFlagOverride? = overrides["$flagName:$tenantId"]
        override suspend fun listOverridesForTenant(tenantId: String): List<FeatureFlagOverride> = overrides.values.filter { it.tenantId == tenantId }
        override suspend fun upsertOverride(override: FeatureFlagOverride): FeatureFlagOverride { overrides["${override.flagName}:${override.tenantId}"] = override; return override }
        override suspend fun deleteOverride(flagName: String, tenantId: String): Boolean = overrides.remove("$flagName:$tenantId") != null
    }

    private class InMemoryRolloutRepo : RolloutRepository {
        private val map = ConcurrentHashMap<String, WorkflowRollout>()
        override suspend fun findRollout(workflowName: String, tenantId: String): WorkflowRollout? = map["$workflowName:$tenantId"]
        override suspend fun listRollouts(tenantId: String?): List<WorkflowRollout> = map.values.toList()
        override suspend fun upsertRollout(rollout: WorkflowRollout): WorkflowRollout { map["${rollout.workflowName}:${rollout.tenantId}"] = rollout; return rollout }
        override suspend fun deleteRollout(workflowName: String, tenantId: String): Boolean = map.remove("$workflowName:$tenantId") != null
    }
}
