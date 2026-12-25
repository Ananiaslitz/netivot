package com.sec.domain.engine

import com.sec.domain.model.ActionSpec
import com.sec.domain.model.EventType
import com.sec.domain.model.Execution
import com.sec.domain.model.ExecutionEvent
import com.sec.domain.model.ExecutionStatus
import com.sec.domain.model.StateNode
import com.sec.domain.model.StateType
import com.sec.domain.model.Transition
import com.sec.domain.model.UuidV7
import com.sec.domain.model.WorkflowDefinition
import com.sec.domain.port.ActionDispatcherPort
import com.sec.domain.port.ActionResult
import com.sec.domain.port.DefinitionRepository
import com.sec.domain.port.ExecutionRepository
import com.sec.domain.port.TaskQueueRepository
import com.sec.domain.port.TaskStatus
import com.sec.domain.port.WorkflowTask
import com.sec.infrastructure.yaml.YamlWorkflowLoader
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class TaskQueueTimerMapChildTest {

    private class InMemoryExecRepo : ExecutionRepository {
        val store = linkedMapOf<UUID, Execution>()
        val events = linkedMapOf<UUID, MutableList<ExecutionEvent>>()

        override suspend fun create(execution: Execution, initialEvent: ExecutionEvent): Execution {
            store[execution.id] = execution
            events.getOrPut(execution.id) { mutableListOf() }.add(initialEvent)
            return execution
        }

        override suspend fun findById(id: UUID) = store[id]
        override suspend fun findByIdempotencyKey(tenantId: String, idempotencyKey: String) =
            store.values.firstOrNull { it.tenantId == tenantId && it.idempotencyKey == idempotencyKey }
        override suspend fun findByCorrelationId(correlationId: String) =
            store.values.firstOrNull { it.correlationId == correlationId }
        override suspend fun findEvents(executionId: UUID) = events[executionId].orEmpty()
        override suspend fun findCompletedStepsDescending(executionId: UUID) =
            events[executionId].orEmpty().filter { it.eventType == EventType.STEP_OK }.reversed()

        override suspend fun updateAndAppendEvent(
            execution: Execution,
            stateName: String,
            eventType: EventType,
            payload: JsonObject
        ): Execution {
            val next = execution.copy(version = execution.version + 1)
            store[next.id] = next
            val list = events.getOrPut(next.id) { mutableListOf() }
            list.add(
                ExecutionEvent(
                    id = UuidV7.generate(),
                    executionId = next.id,
                    sequenceNum = list.size + 1,
                    stateName = stateName,
                    eventType = eventType,
                    payload = payload,
                    createdAt = Instant.now()
                )
            )
            return next
        }

        override suspend fun claimExpiredExecutions(limit: Int) = emptyList<Execution>()
        override suspend fun claimStuckExecutions(staleThresholdMs: Long, limit: Int) = emptyList<Execution>()
        override suspend fun listExecutions(status: ExecutionStatus?, workflowName: String?, tenantId: String?, query: String?, limit: Int, offset: Int, cursorCreatedAt: Instant?, cursorId: UUID?) = emptyList<Execution>()
        override suspend fun deleteExpiredTerminalExecutions(olderThanDays: Int, batchSize: Int) = 0
    }

    private class InMemoryTaskQueue : TaskQueueRepository {
        val tasks = mutableListOf<WorkflowTask>()
        override suspend fun enqueue(task: WorkflowTask): WorkflowTask {
            tasks.add(task)
            return task
        }
        override suspend fun poll(tenantId: String, queueName: String, workerId: String, leaseMs: Long) =
            tasks.firstOrNull { it.tenantId == tenantId && it.queueName == queueName && it.status == TaskStatus.PENDING }
        override suspend fun heartbeat(taskId: UUID, taskToken: UUID, leaseMs: Long) = true
        override suspend fun complete(taskId: UUID, taskToken: UUID) = tasks.firstOrNull { it.id == taskId }
        override suspend fun fail(taskId: UUID, taskToken: UUID) = tasks.firstOrNull { it.id == taskId }
    }

    @Test
    fun `YamlWorkflowLoader and GraphValidator accept timer, child_workflow, map, and task_queue`() {
        val yaml = """
            name: wave2-demo
            version: 1.0.0
            initial_state: ENQUEUE_WORKER
            states:
              ENQUEUE_WORKER:
                type: task
                action:
                  task_queue: billing-workers
                  timeout_ms: 60000
                transitions:
                  - target: SLEEP_STEP
              SLEEP_STEP:
                type: timer
                duration_ms: 5000
                transitions:
                  - target: FAN_OUT
              FAN_OUT:
                type: map
                items_path: items
                max_concurrency: 4
                action:
                  url: http://localhost/item
                transitions:
                  - target: CHILD_STEP
              CHILD_STEP:
                type: child_workflow
                child_workflow: sub-wf
                transitions:
                  - target: DONE
              DONE:
                type: end
                terminal_status: COMPLETED
        """.trimIndent()

        val def = YamlWorkflowLoader().parseAndValidate(yaml)
        assertEquals("billing-workers", def.states["ENQUEUE_WORKER"]?.action?.taskQueue)
        assertEquals(5000L, def.states["SLEEP_STEP"]?.durationMs)
        assertEquals("items", def.states["FAN_OUT"]?.itemsPath)
        assertEquals("sub-wf", def.states["CHILD_STEP"]?.childWorkflow)
    }

    @Test
    fun `SagaEngine executes durable TIMER, MAP fan-out, CHILD_WORKFLOW, and pull-based task_queue`() = runBlocking {
        val execRepo = InMemoryExecRepo()
        val taskQueue = InMemoryTaskQueue()
        val childDef = WorkflowDefinition(
            name = "sub-wf",
            version = "1.0.0",
            initialState = "SUB_END",
            states = mapOf("SUB_END" to StateNode("SUB_END", StateType.END, terminalStatus = ExecutionStatus.COMPLETED)),
            checksumSha256 = "c",
            rawYaml = ""
        )
        val mainDef = WorkflowDefinition(
            name = "main-wf",
            version = "1.0.0",
            initialState = "PULL_TASK",
            states = mapOf(
                "PULL_TASK" to StateNode(
                    name = "PULL_TASK",
                    type = StateType.TASK,
                    action = ActionSpec(taskQueue = "q1", timeoutMs = 10_000L),
                    transitions = listOf(Transition(null, "SLEEP"))
                ),
                "SLEEP" to StateNode(
                    name = "SLEEP",
                    type = StateType.TIMER,
                    durationMs = 2_000L,
                    transitions = listOf(Transition(null, "FAN"))
                ),
                "FAN" to StateNode(
                    name = "FAN",
                    type = StateType.MAP,
                    itemsPath = "items",
                    maxConcurrency = 2,
                    action = ActionSpec(url = "http://localhost/item"),
                    transitions = listOf(Transition(null, "CHILD"))
                ),
                "CHILD" to StateNode(
                    name = "CHILD",
                    type = StateType.CHILD_WORKFLOW,
                    childWorkflow = "sub-wf",
                    transitions = listOf(Transition(null, "DONE"))
                ),
                "DONE" to StateNode("DONE", StateType.END, terminalStatus = ExecutionStatus.COMPLETED)
            ),
            checksumSha256 = "m",
            rawYaml = ""
        )
        val defRepo = object : DefinitionRepository {
            override suspend fun upsertAndVerify(definition: WorkflowDefinition) {}
            override suspend fun findLatest(name: String) = if (name == "sub-wf") childDef else mainDef
            override suspend fun findByNameAndVersion(name: String, version: String) = findLatest(name)
            override suspend fun findAllLatest() = listOf(mainDef, childDef)
        }
        val dispatcher = object : ActionDispatcherPort {
            override suspend fun dispatch(
                action: ActionSpec,
                executionId: UUID,
                idempotencyKey: String,
                traceId: String?,
                payload: JsonObject,
                fencingToken: Long?
            ) = ActionResult.Success(200, buildJsonObject { put("echo", payload["item"] ?: JsonPrimitive("ok")) })
        }
        val comp = CompensationEngine(execRepo, dispatcher)
        val engine = SagaEngine(execRepo, dispatcher, ConditionEvaluator(), comp, taskQueueRepository = taskQueue, definitionRepository = defRepo)

        val now = Instant.now()
        val initialPayload = buildJsonObject {
            put("items", JsonArray(listOf(JsonPrimitive("a"), JsonPrimitive("b"))))
        }
        val exec = Execution(
            id = UuidV7.generate(),
            workflowName = "main-wf",
            workflowVersion = "1.0.0",
            idempotencyKey = "idem-1",
            correlationId = "corr-1",
            currentState = "PULL_TASK",
            status = ExecutionStatus.RUNNING,
            contextData = initialPayload,
            createdAt = now,
            updatedAt = now
        )
        execRepo.create(exec, ExecutionEvent(UuidV7.generate(), exec.id, 1, "PULL_TASK", EventType.WORKFLOW_STARTED, initialPayload, now))

        // 1. Pauses at pull-based task_queue
        val afterPull = engine.runFromCurrentState(exec, mainDef)
        assertEquals(ExecutionStatus.WAITING_ASYNC, afterPull.status)
        assertEquals(1, taskQueue.tasks.size)

        // 2. Resume advances into TIMER and parks WAITING_ASYNC with timeoutAt
        val afterTimer = engine.resume(afterPull, mainDef, "TASK_COMPLETED", JsonObject(emptyMap()))
        assertEquals(ExecutionStatus.WAITING_ASYNC, afterTimer.status)
        assertEquals("SLEEP", afterTimer.currentState)
        assertNotNull(afterTimer.timeoutAt)

        // 3. Timer fires -> executes MAP (2 items) + CHILD_WORKFLOW -> COMPLETED
        val completed = engine.handleTimeout(afterTimer, mainDef)
        assertEquals(ExecutionStatus.COMPLETED, completed.status)
        val mapResults = completed.contextData["map_results"] as? JsonArray
        assertNotNull(mapResults)
        assertEquals(2, mapResults.size)
        assertTrue(execRepo.store.values.any { it.parentExecutionId == exec.id })
    }

    @Test
    fun `SagaEngine parks parent in WAITING_ASYNC when child workflow enters WAITING_ASYNC`() = runBlocking {
        val execRepo = InMemoryExecRepo()
        val asyncChildDef = WorkflowDefinition(
            name = "async-child",
            version = "1.0.0",
            initialState = "WAIT_STEP",
            states = mapOf(
                "WAIT_STEP" to StateNode("WAIT_STEP", StateType.TIMER, durationMs = 5_000L, transitions = listOf(Transition(null, "END"))),
                "END" to StateNode("END", StateType.END, terminalStatus = ExecutionStatus.COMPLETED)
            ),
            checksumSha256 = "ac",
            rawYaml = ""
        )
        val parentDef = WorkflowDefinition(
            name = "parent-wf",
            version = "1.0.0",
            initialState = "CALL_CHILD",
            states = mapOf(
                "CALL_CHILD" to StateNode("CALL_CHILD", StateType.CHILD_WORKFLOW, childWorkflow = "async-child", transitions = listOf(Transition(null, "DONE"))),
                "DONE" to StateNode("DONE", StateType.END, terminalStatus = ExecutionStatus.COMPLETED)
            ),
            checksumSha256 = "pw",
            rawYaml = ""
        )
        val defRepo = object : DefinitionRepository {
            override suspend fun upsertAndVerify(definition: WorkflowDefinition) {}
            override suspend fun findLatest(name: String) = if (name == "async-child") asyncChildDef else parentDef
            override suspend fun findByNameAndVersion(name: String, version: String) = findLatest(name)
            override suspend fun findAllLatest() = listOf(parentDef, asyncChildDef)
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
        val engine = SagaEngine(execRepo, dispatcher, ConditionEvaluator(), CompensationEngine(execRepo, dispatcher), definitionRepository = defRepo)
        val now = Instant.now()
        val exec = Execution(UuidV7.generate(), "parent-wf", "1.0.0", "idem-p", "corr-p", "CALL_CHILD", ExecutionStatus.RUNNING, JsonObject(emptyMap()), createdAt = now, updatedAt = now)
        execRepo.create(exec, ExecutionEvent(UuidV7.generate(), exec.id, 1, "CALL_CHILD", EventType.WORKFLOW_STARTED, JsonObject(emptyMap()), now))

        val parked = engine.runFromCurrentState(exec, parentDef)
        assertEquals(ExecutionStatus.WAITING_ASYNC, parked.status)
        assertEquals("CALL_CHILD", parked.currentState)
    }
}
