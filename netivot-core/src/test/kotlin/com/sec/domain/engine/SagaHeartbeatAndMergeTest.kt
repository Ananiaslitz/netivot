package com.sec.domain.engine

import com.sec.domain.model.ActionSpec
import com.sec.domain.model.EventType
import com.sec.domain.model.Execution
import com.sec.domain.model.ExecutionEvent
import com.sec.domain.model.ExecutionStatus
import com.sec.domain.model.OptimisticLockException
import com.sec.domain.model.StateNode
import com.sec.domain.model.StateType
import com.sec.domain.model.Transition
import com.sec.domain.model.UuidV7
import com.sec.domain.model.WorkflowDefinition
import com.sec.domain.port.ActionDispatcherPort
import com.sec.domain.port.ActionResult
import com.sec.domain.port.ExecutionRepository
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.time.Instant
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class SagaHeartbeatAndMergeTest {

    private fun sampleDef() = WorkflowDefinition(
        name = "hb-test",
        version = "1.0.0",
        initialState = "STEP_1",
        states = mapOf(
            "STEP_1" to StateNode(
                name = "STEP_1",
                type = StateType.TASK,
                action = ActionSpec(url = "http://localhost/step1"),
                compensation = ActionSpec(url = "http://localhost/comp1"),
                transitions = listOf(Transition(condition = null, target = "DONE"))
            ),
            "DONE" to StateNode(name = "DONE", type = StateType.END, terminalStatus = ExecutionStatus.COMPLETED)
        ),
        checksumSha256 = "test",
        rawYaml = ""
    )

    private fun sampleExec(status: ExecutionStatus = ExecutionStatus.RUNNING) = Execution(
        id = UuidV7.generate(),
        workflowName = "hb-test",
        workflowVersion = "1.0.0",
        idempotencyKey = "idem-${UuidV7.generate()}",
        correlationId = "corr-1",
        currentState = "STEP_1",
        status = status,
        contextData = JsonObject(emptyMap()),
        tenantId = "default",
        version = 1L,
        createdAt = Instant.now(),
        updatedAt = Instant.now()
    )

    private class StubExecRepo(
        private val renewResults: List<Result<Boolean>>
    ) : ExecutionRepository {
        val calls = AtomicInteger(0)
        override suspend fun create(execution: Execution, initialEvent: ExecutionEvent) = execution
        override suspend fun findById(id: UUID): Execution? = null
        override suspend fun findByIdempotencyKey(tenantId: String, idempotencyKey: String): Execution? = null
        override suspend fun findByCorrelationId(correlationId: String): Execution? = null
        override suspend fun findEvents(executionId: UUID): List<ExecutionEvent> = emptyList()
        override suspend fun findCompletedStepsDescending(executionId: UUID): List<ExecutionEvent> = listOf(
            ExecutionEvent(
                id = UuidV7.generate(),
                executionId = executionId,
                sequenceNum = 1,
                stateName = "STEP_1",
                eventType = EventType.STEP_OK,
                payload = JsonObject(emptyMap()),
                createdAt = Instant.now()
            )
        )
        override suspend fun updateAndAppendEvent(execution: Execution, stateName: String, eventType: EventType, payload: JsonObject) = execution.copy(version = execution.version + 1)
        override suspend fun renewLease(executionId: UUID, expectedVersion: Long): Boolean {
            val idx = calls.getAndIncrement()
            val res = renewResults.getOrElse(idx) { renewResults.last() }
            return res.getOrThrow()
        }
        override suspend fun claimExpiredExecutions(limit: Int) = emptyList<Execution>()
        override suspend fun claimStuckExecutions(staleThresholdMs: Long, limit: Int) = emptyList<Execution>()
        override suspend fun listExecutions(status: ExecutionStatus?, workflowName: String?, tenantId: String?, query: String?, limit: Int, offset: Int, cursorCreatedAt: Instant?, cursorId: UUID?) = emptyList<Execution>()
        override suspend fun deleteExpiredTerminalExecutions(olderThanDays: Int, batchSize: Int) = 0
    }

    @Test
    fun `SagaEngine aborts slow step with OptimisticLockException when renewLease returns false`() = runBlocking {
        val repo = StubExecRepo(listOf(Result.success(false)))
        val dispatcher = object : ActionDispatcherPort {
            override suspend fun dispatch(
                action: ActionSpec,
                executionId: UUID,
                idempotencyKey: String,
                traceId: String?,
                payload: JsonObject,
                fencingToken: Long?
            ): ActionResult {
                delay(300L)
                return ActionResult.Success(200, JsonObject(emptyMap()))
            }
        }
        val cond = ConditionEvaluator()
        val comp = CompensationEngine(repo, dispatcher, leaseHeartbeatIntervalMs = 20L)
        val engine = SagaEngine(repo, dispatcher, cond, comp, leaseHeartbeatIntervalMs = 20L)

        assertFailsWith<OptimisticLockException> {
            engine.runFromCurrentState(sampleExec(), sampleDef())
        }
        assertTrue(repo.calls.get() >= 1)
    }

    @Test
    fun `SagaEngine aborts after 2 consecutive renewLease exceptions instead of masking DB partition`() = runBlocking {
        val repo = StubExecRepo(listOf(Result.failure(RuntimeException("DB down")), Result.failure(RuntimeException("DB down"))))
        val dispatcher = object : ActionDispatcherPort {
            override suspend fun dispatch(
                action: ActionSpec,
                executionId: UUID,
                idempotencyKey: String,
                traceId: String?,
                payload: JsonObject,
                fencingToken: Long?
            ): ActionResult {
                delay(300L)
                return ActionResult.Success(200, JsonObject(emptyMap()))
            }
        }
        val cond = ConditionEvaluator()
        val comp = CompensationEngine(repo, dispatcher, leaseHeartbeatIntervalMs = 20L)
        val engine = SagaEngine(repo, dispatcher, cond, comp, leaseHeartbeatIntervalMs = 20L)

        assertFailsWith<OptimisticLockException> {
            engine.runFromCurrentState(sampleExec(), sampleDef())
        }
        assertEquals(2, repo.calls.get())
    }

    @Test
    fun `CompensationEngine aborts when renewLease returns false`() = runBlocking {
        val repo = StubExecRepo(listOf(Result.success(false)))
        val dispatcher = object : ActionDispatcherPort {
            override suspend fun dispatch(
                action: ActionSpec,
                executionId: UUID,
                idempotencyKey: String,
                traceId: String?,
                payload: JsonObject,
                fencingToken: Long?
            ): ActionResult {
                delay(300L)
                return ActionResult.Success(200, JsonObject(emptyMap()))
            }
        }
        val comp = CompensationEngine(repo, dispatcher, leaseHeartbeatIntervalMs = 20L)

        assertFailsWith<OptimisticLockException> {
            comp.compensate(sampleExec(ExecutionStatus.COMPENSATING), sampleDef(), "test")
        }
    }

    @Test
    fun `JsonMerge mergeAll handles overwriting overlays without quadratic degradation`() {
        val base = JsonObject(mapOf("k" to JsonPrimitive("v")))
        val overlays = (1..200).map {
            JsonObject(mapOf("shared" to JsonPrimitive("x".repeat(4000))))
        }
        val merged = JsonMerge.mergeAll(base, overlays, maxBytes = 262_144)
        assertEquals("x".repeat(4000), (merged["shared"] as JsonPrimitive).content)
    }
}
