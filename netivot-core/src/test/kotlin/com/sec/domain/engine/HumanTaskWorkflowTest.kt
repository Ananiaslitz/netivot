package com.sec.domain.engine

import com.sec.domain.model.EventType
import com.sec.domain.model.Execution
import com.sec.domain.model.ExecutionEvent
import com.sec.domain.model.ExecutionStatus
import com.sec.domain.model.UuidV7
import com.sec.domain.port.ActionDispatcherPort
import com.sec.domain.port.ActionResult
import com.sec.domain.port.ExecutionRepository
import com.sec.domain.port.HumanTask
import com.sec.domain.port.HumanTaskRepository
import com.sec.domain.port.HumanTaskStatus
import com.sec.infrastructure.yaml.YamlWorkflowLoader
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class HumanTaskWorkflowTest {

    private class InMemoryExecRepo : ExecutionRepository {
        val store = linkedMapOf<UUID, Execution>()
        val events = linkedMapOf<UUID, MutableList<ExecutionEvent>>()
        override suspend fun create(execution: Execution, initialEvent: ExecutionEvent): Execution {
            store[execution.id] = execution
            events.getOrPut(execution.id) { mutableListOf() }.add(initialEvent)
            return execution
        }
        override suspend fun findById(id: UUID) = store[id]
        override suspend fun findByIdempotencyKey(tenantId: String, idempotencyKey: String) = null
        override suspend fun findByCorrelationId(correlationId: String) = null
        override suspend fun findEvents(executionId: UUID) = events[executionId].orEmpty()
        override suspend fun findCompletedStepsDescending(executionId: UUID) = emptyList<ExecutionEvent>()
        override suspend fun updateAndAppendEvent(execution: Execution, stateName: String, eventType: EventType, payload: JsonObject): Execution {
            val next = execution.copy(version = execution.version + 1)
            store[next.id] = next
            val list = events.getOrPut(next.id) { mutableListOf() }
            list.add(ExecutionEvent(UuidV7.generate(), next.id, list.size + 1, stateName, eventType, payload, Instant.now()))
            return next
        }
        override suspend fun claimExpiredExecutions(limit: Int) = emptyList<Execution>()
        override suspend fun claimStuckExecutions(staleThresholdMs: Long, limit: Int) = emptyList<Execution>()
        override suspend fun listExecutions(status: ExecutionStatus?, workflowName: String?, tenantId: String?, query: String?, limit: Int, offset: Int, cursorCreatedAt: Instant?, cursorId: UUID?) = emptyList<Execution>()
        override suspend fun deleteExpiredTerminalExecutions(olderThanDays: Int, batchSize: Int) = 0
    }

    private class InMemoryHumanRepo : HumanTaskRepository {
        val tasks = linkedMapOf<UUID, HumanTask>()
        override suspend fun create(task: HumanTask): HumanTask {
            tasks[task.id] = task
            return task
        }
        override suspend fun findById(id: UUID) = tasks[id]
        override suspend fun listInbox(tenantId: String, status: HumanTaskStatus?, assignee: String?, limit: Int) =
            tasks.values.filter { it.tenantId == tenantId }.take(limit)
        override suspend fun claim(taskId: UUID, actor: String, tenantId: String?) =
            tasks[taskId]?.copy(status = HumanTaskStatus.CLAIMED, claimedBy = actor)?.also { tasks[taskId] = it }
        override suspend fun complete(taskId: UUID, actor: String, approved: Boolean, formData: JsonObject, tenantId: String?) =
            tasks[taskId]?.copy(
                status = if (approved) HumanTaskStatus.COMPLETED else HumanTaskStatus.REJECTED,
                completedBy = actor,
                formData = formData
            )?.also { tasks[taskId] = it }
    }

    @Test
    fun `YamlWorkflowLoader, MermaidRenderer, and SagaEngine support human_task with SLA and approval resume`() = runBlocking {
        val yaml = """
            name: human-approval
            version: 1.0.0
            initial_state: MANAGER_APPROVAL
            states:
              MANAGER_APPROVAL:
                type: human_task
                human_task:
                  title: "Approve Wire Transfer"
                  candidate_groups: ["finance"]
                  sla_ms: 60000
                  on_sla_breach: ESCALATED
                transitions:
                  - condition: "payload.approved == true"
                    target: DONE
                  - target: COMPENSATE
              ESCALATED:
                type: end
                terminal_status: FAILED
              DONE:
                type: end
                terminal_status: COMPLETED
        """.trimIndent()

        val def = YamlWorkflowLoader().parseAndValidate(yaml)
        val mermaid = MermaidRenderer.render(def)
        assertTrue(mermaid.contains("human_task"))

        val execRepo = InMemoryExecRepo()
        val humanRepo = InMemoryHumanRepo()
        val dispatcher = object : ActionDispatcherPort {
            override suspend fun dispatch(
                action: com.sec.domain.model.ActionSpec,
                executionId: UUID,
                idempotencyKey: String,
                traceId: String?,
                payload: JsonObject,
                fencingToken: Long?
            ) = ActionResult.Success(200, JsonObject(emptyMap()))
        }
        val comp = CompensationEngine(execRepo, dispatcher)
        val engine = SagaEngine(execRepo, dispatcher, ConditionEvaluator(), comp, humanTaskRepository = humanRepo)

        val now = Instant.now()
        val exec = Execution(
            id = UuidV7.generate(),
            workflowName = def.name,
            workflowVersion = def.version,
            idempotencyKey = "idem-ht",
            correlationId = "corr-ht",
            currentState = def.initialState,
            status = ExecutionStatus.RUNNING,
            contextData = JsonObject(emptyMap()),
            createdAt = now,
            updatedAt = now
        )
        execRepo.create(exec, ExecutionEvent(UuidV7.generate(), exec.id, 1, def.initialState, EventType.WORKFLOW_STARTED, JsonObject(emptyMap()), now))

        val waiting = engine.runFromCurrentState(exec, def)
        assertEquals(ExecutionStatus.WAITING_ASYNC, waiting.status)
        assertEquals(1, humanRepo.tasks.size)

        val approved = engine.resume(
            waiting,
            def,
            "HUMAN_APPROVED",
            buildJsonObject { put("approved", JsonPrimitive(true)) }
        )
        assertEquals(ExecutionStatus.COMPLETED, approved.status)

        // SLA breach path: waiting -> handleTimeout -> ESCALATED (FAILED)
        val execSla = exec.copy(id = UuidV7.generate(), idempotencyKey = "idem-sla", correlationId = "corr-sla")
        execRepo.create(execSla, ExecutionEvent(UuidV7.generate(), execSla.id, 1, def.initialState, EventType.WORKFLOW_STARTED, JsonObject(emptyMap()), now))
        val waitingSla = engine.runFromCurrentState(execSla, def)
        val breached = engine.handleTimeout(waitingSla, def)
        assertEquals(ExecutionStatus.FAILED, breached.status)
        assertEquals("ESCALATED", breached.currentState)
    }
}
