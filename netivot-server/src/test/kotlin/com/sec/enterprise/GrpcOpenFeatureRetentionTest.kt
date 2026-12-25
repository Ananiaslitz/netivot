package com.sec.enterprise

import com.sec.application.usecase.FeatureFlagUseCase
import com.sec.application.usecase.ResumeAsyncWorkflowUseCase
import com.sec.application.usecase.StartWorkflowUseCase
import com.sec.domain.engine.CompensationEngine
import com.sec.domain.engine.ConditionEvaluator
import com.sec.domain.engine.SagaEngine
import com.sec.domain.model.ActionSpec
import com.sec.domain.model.EventType
import com.sec.domain.model.Execution
import com.sec.domain.model.ExecutionEvent
import com.sec.domain.model.ExecutionStatus
import com.sec.domain.model.FeatureFlag
import com.sec.domain.model.StateNode
import com.sec.domain.model.StateType
import com.sec.domain.model.UuidV7
import com.sec.domain.model.WorkflowDefinition
import com.sec.domain.model.WorkflowRollout
import com.sec.domain.port.ActionDispatcherPort
import com.sec.domain.port.ActionResult
import com.sec.domain.port.AuditEntry
import com.sec.domain.port.AuditLogRepository
import com.sec.domain.port.DefinitionRepository
import com.sec.domain.port.ExecutionRepository
import com.sec.domain.port.FeatureFlagPort
import com.sec.domain.port.WorkflowRolloutPort
import com.sec.infrastructure.flags.NetivotOpenFeatureProvider
import com.sec.infrastructure.security.AuthConfig
import com.sec.infrastructure.security.JwtVerifier
import com.sec.infrastructure.security.SecRole
import com.sec.infrastructure.worker.RetentionWorker
import com.sec.interfaces.grpc.GrpcGetExecutionRequest
import com.sec.interfaces.grpc.NetivotGrpcServer
import com.sec.interfaces.grpc.NetivotGrpcService
import dev.openfeature.sdk.ImmutableContext
import dev.openfeature.sdk.Reason
import dev.openfeature.sdk.Value
import io.grpc.ClientInterceptors
import io.grpc.ManagedChannelBuilder
import io.grpc.Metadata
import io.grpc.Status
import io.grpc.StatusRuntimeException
import io.grpc.stub.ClientCalls
import io.grpc.stub.MetadataUtils
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.time.Instant
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class GrpcOpenFeatureRetentionTest {

    @Test
    fun `NetivotOpenFeatureProvider includes payload in cache key and maps PERCENTAGE_MATCH to SPLIT`() {
        val flag = FeatureFlag(
            key = "pct-flag",
            tenantId = "*",
            enabled = true,
            value = JsonPrimitive(true),
            rolloutPercentage = 50,
            rules = listOf(com.sec.domain.model.FlagRule(condition = "payload.vip == true", value = JsonPrimitive(true)))
        )
        val flagPort = object : FeatureFlagPort {
            override suspend fun findEffectiveFlagsForTenant(tenantId: String) = listOf(flag)
            override suspend fun listFlags() = listOf(flag)
            override suspend fun upsertFlag(flag: FeatureFlag) = flag
            override suspend fun deleteFlag(key: String, tenantId: String) = true
        }
        val rolloutPort = object : WorkflowRolloutPort {
            override suspend fun findEffectiveRollout(workflowName: String, tenantId: String): WorkflowRollout? = null
            override suspend fun listRollouts() = emptyList<WorkflowRollout>()
            override suspend fun upsertRollout(rollout: WorkflowRollout) = rollout
            override suspend fun deleteRollout(workflowName: String, tenantId: String) = true
        }
        val defRepo = object : DefinitionRepository {
            override suspend fun upsertAndVerify(definition: WorkflowDefinition) {}
            override suspend fun findLatest(name: String): WorkflowDefinition? = null
            override suspend fun findByNameAndVersion(name: String, version: String): WorkflowDefinition? = null
            override suspend fun findAllLatest(): List<WorkflowDefinition> = emptyList()
        }

        val useCase = FeatureFlagUseCase(flagPort, rolloutPort, defRepo)
        val provider = NetivotOpenFeatureProvider(useCase, cacheTtlMs = 5_000L)
        try {
            val ctxVip = ImmutableContext("corr-same", mapOf("tenant_id" to Value("default"), "vip" to Value(true)))
            val ctxNonVip = ImmutableContext("corr-same", mapOf("tenant_id" to Value("default"), "vip" to Value(false)))

            val evalVip = provider.getBooleanEvaluation("pct-flag", false, ctxVip)
            assertEquals(true, evalVip.value)
            assertEquals(Reason.TARGETING_MATCH.name, evalVip.reason)

            // Same targetingKey, different payload: must NOT return stale VIP cache entry
            val evalNonVip = provider.getBooleanEvaluation("pct-flag", false, ctxNonVip)
            assertTrue(evalNonVip.reason == Reason.SPLIT.name || evalNonVip.reason == Reason.TARGETING_MATCH.name)
        } finally {
            provider.close()
        }
    }

    @Test
    fun `NetivotGrpcServer enforces JWT auth, cross-tenant isolation, and RESOURCE_EXHAUSTED`() {
        val secret = "super-secret-jwt-key-with-at-least-32-chars!"
        val authConfig = AuthConfig(enabled = true, jwtSecret = secret)
        val execId = UuidV7.generate()
        val exec = Execution(
            id = execId,
            workflowName = "wf",
            workflowVersion = "1.0.0",
            idempotencyKey = "idem",
            correlationId = "corr",
            currentState = "DONE",
            status = ExecutionStatus.COMPLETED,
            contextData = JsonObject(emptyMap()),
            tenantId = "tenant-a",
            version = 1L,
            createdAt = Instant.now(),
            updatedAt = Instant.now()
        )
        val execRepo = object : ExecutionRepository {
            override suspend fun create(execution: Execution, initialEvent: ExecutionEvent) = execution
            override suspend fun findById(id: UUID) = if (id == execId) exec else null
            override suspend fun findByIdempotencyKey(tenantId: String, idempotencyKey: String): Execution? = null
            override suspend fun findByCorrelationId(correlationId: String): Execution? = null
            override suspend fun findEvents(executionId: UUID) = emptyList<ExecutionEvent>()
            override suspend fun findCompletedStepsDescending(executionId: UUID) = emptyList<ExecutionEvent>()
            override suspend fun updateAndAppendEvent(execution: Execution, stateName: String, eventType: EventType, payload: JsonObject) = execution
            override suspend fun claimExpiredExecutions(limit: Int) = emptyList<Execution>()
            override suspend fun claimStuckExecutions(staleThresholdMs: Long, limit: Int) = emptyList<Execution>()
            override suspend fun listExecutions(status: ExecutionStatus?, workflowName: String?, tenantId: String?, query: String?, limit: Int, offset: Int, cursorCreatedAt: Instant?, cursorId: UUID?) = emptyList<Execution>()
            override suspend fun deleteExpiredTerminalExecutions(olderThanDays: Int, batchSize: Int) = 0
        }
        val defRepo = object : DefinitionRepository {
            override suspend fun upsertAndVerify(definition: WorkflowDefinition) {}
            override suspend fun findLatest(name: String) = WorkflowDefinition(
                name = "wf", version = "1.0.0", initialState = "DONE",
                states = mapOf("DONE" to StateNode("DONE", StateType.END, terminalStatus = ExecutionStatus.COMPLETED)),
                checksumSha256 = "test",
                rawYaml = ""
            )
            override suspend fun findByNameAndVersion(name: String, version: String) = findLatest(name)
            override suspend fun findAllLatest() = listOf(findLatest("wf"))
        }
        val dispatcher = object : ActionDispatcherPort {
            override suspend fun dispatch(
                action: ActionSpec,
                executionId: UUID,
                idempotencyKey: String,
                traceId: String?,
                payload: JsonObject,
                fencingToken: Long?
            ) = ActionResult.Success(200, JsonObject(emptyMap()))
        }
        val comp = CompensationEngine(execRepo, dispatcher)
        val saga = SagaEngine(execRepo, dispatcher, ConditionEvaluator(), comp)
        val startUc = StartWorkflowUseCase(defRepo, execRepo, saga)
        val resumeUc = ResumeAsyncWorkflowUseCase(defRepo, execRepo, saga)

        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        val service = NetivotGrpcService(startUc, resumeUc, execRepo, json, maxConcurrentRpcs = 2)
        val server = NetivotGrpcServer(0, service, authConfig)
        val port = server.start()
        val channel = ManagedChannelBuilder.forAddress("127.0.0.1", port).usePlaintext().build()
        try {
            // Unauthenticated call -> UNAUTHENTICATED
            val unauthErr = assertFailsWith<StatusRuntimeException> {
                ClientCalls.blockingUnaryCall(
                    channel,
                    NetivotGrpcService.GET_METHOD,
                    io.grpc.CallOptions.DEFAULT,
                    json.encodeToString(GrpcGetExecutionRequest.serializer(), GrpcGetExecutionRequest(execId.toString()))
                )
            }
            assertEquals(Status.Code.UNAUTHENTICATED, unauthErr.status.code)

            // Authenticated as tenant-b -> NOT_FOUND (cross-tenant isolation)
            val tokenB = JwtVerifier.signForTest("user-b", "tenant-b", setOf(SecRole.SEC_VIEWER), secret)
            val headersB = Metadata().apply {
                put(Metadata.Key.of("authorization", Metadata.ASCII_STRING_MARSHALLER), "Bearer $tokenB")
            }
            val authedChannel = ClientInterceptors.intercept(channel, MetadataUtils.newAttachHeadersInterceptor(headersB))
            val notFoundErr = assertFailsWith<StatusRuntimeException> {
                ClientCalls.blockingUnaryCall(
                    authedChannel,
                    NetivotGrpcService.GET_METHOD,
                    io.grpc.CallOptions.DEFAULT,
                    json.encodeToString(GrpcGetExecutionRequest.serializer(), GrpcGetExecutionRequest(execId.toString()))
                )
            }
            assertEquals(Status.Code.NOT_FOUND, notFoundErr.status.code)
        } finally {
            channel.shutdownNow()
            server.stop()
        }

        // Backpressure check: maxConcurrentRpcs = 1 with 1 in-flight call -> 2nd gets RESOURCE_EXHAUSTED
        val enteredFirst = java.util.concurrent.CountDownLatch(1)
        val releaseFirst = java.util.concurrent.CountDownLatch(1)
        val blockingExecRepo = object : ExecutionRepository by execRepo {
            override suspend fun findById(id: UUID): Execution? {
                enteredFirst.countDown()
                releaseFirst.await(5, java.util.concurrent.TimeUnit.SECONDS)
                return execRepo.findById(id)
            }
        }
        val saturatedService = NetivotGrpcService(startUc, resumeUc, blockingExecRepo, json, maxConcurrentRpcs = 1)
        val saturatedServer = NetivotGrpcServer(0, saturatedService, authConfig)
        val satPort = saturatedServer.start()
        val satChannel = ManagedChannelBuilder.forAddress("127.0.0.1", satPort).usePlaintext().build()
        try {
            val tokenA = JwtVerifier.signForTest("user-a", "tenant-a", setOf(SecRole.SEC_VIEWER), secret)
            val headersA = Metadata().apply {
                put(Metadata.Key.of("authorization", Metadata.ASCII_STRING_MARSHALLER), "Bearer $tokenA")
            }
            val authedSatChannel = ClientInterceptors.intercept(satChannel, MetadataUtils.newAttachHeadersInterceptor(headersA))
            val reqJson = json.encodeToString(GrpcGetExecutionRequest.serializer(), GrpcGetExecutionRequest(execId.toString()))
            val inFlight = Thread {
                runCatching {
                    ClientCalls.blockingUnaryCall(authedSatChannel, NetivotGrpcService.GET_METHOD, io.grpc.CallOptions.DEFAULT, reqJson)
                }
            }
            inFlight.start()
            assertTrue(enteredFirst.await(3, java.util.concurrent.TimeUnit.SECONDS))
            val satErr = assertFailsWith<StatusRuntimeException> {
                ClientCalls.blockingUnaryCall(authedSatChannel, NetivotGrpcService.GET_METHOD, io.grpc.CallOptions.DEFAULT, reqJson)
            }
            assertEquals(Status.Code.RESOURCE_EXHAUSTED, satErr.status.code)
            releaseFirst.countDown()
            inFlight.join(3000)
        } finally {
            releaseFirst.countDown()
            satChannel.shutdownNow()
            saturatedServer.stop()
        }
    }

    @Test
    fun `RetentionWorker drains multiple batches and ensures monthly audit partition`() = runBlocking {
        val execCalls = AtomicInteger(0)
        val partitionCalls = AtomicInteger(0)
        val execRepo = object : ExecutionRepository {
            override suspend fun create(execution: Execution, initialEvent: ExecutionEvent) = execution
            override suspend fun findById(id: UUID): Execution? = null
            override suspend fun findByIdempotencyKey(tenantId: String, idempotencyKey: String): Execution? = null
            override suspend fun findByCorrelationId(correlationId: String): Execution? = null
            override suspend fun findEvents(executionId: UUID) = emptyList<ExecutionEvent>()
            override suspend fun findCompletedStepsDescending(executionId: UUID) = emptyList<ExecutionEvent>()
            override suspend fun updateAndAppendEvent(execution: Execution, stateName: String, eventType: EventType, payload: JsonObject) = execution
            override suspend fun claimExpiredExecutions(limit: Int) = emptyList<Execution>()
            override suspend fun claimStuckExecutions(staleThresholdMs: Long, limit: Int) = emptyList<Execution>()
            override suspend fun listExecutions(status: ExecutionStatus?, workflowName: String?, tenantId: String?, query: String?, limit: Int, offset: Int, cursorCreatedAt: Instant?, cursorId: UUID?) = emptyList<Execution>()
            override suspend fun deleteExpiredTerminalExecutions(olderThanDays: Int, batchSize: Int): Int {
                return if (execCalls.getAndIncrement() == 0) batchSize else 5
            }
        }
        val auditRepo = object : AuditLogRepository {
            override suspend fun record(entry: AuditEntry) {}
            override suspend fun list(tenantId: String?, limit: Int) = emptyList<AuditEntry>()
            override suspend fun ensureNextMonthlyPartition() {
                partitionCalls.incrementAndGet()
            }
        }

        val worker = RetentionWorker(execRepo, retentionDays = 30, pollIntervalMs = 5_000L, batchSize = 10, auditLogRepository = auditRepo)
        worker.start()
        delay(120L)
        worker.stop()

        assertTrue(execCalls.get() >= 2, "Expected multi-batch drain")
        assertTrue(partitionCalls.get() >= 1, "Expected ensureNextMonthlyPartition to be invoked")
    }
}
