package com.sec.domain.engine

import com.sec.domain.model.EventType
import com.sec.domain.model.Execution
import com.sec.domain.model.ExecutionEvent
import com.sec.domain.model.ExecutionStatus
import com.sec.domain.model.InvalidExecutionStateException
import com.sec.domain.model.OptimisticLockException
import com.sec.domain.model.StateNode
import com.sec.domain.model.StateType
import com.sec.domain.model.UuidV7
import com.sec.domain.model.WorkflowDefinition
import com.sec.domain.model.WorkflowNotFoundException
import com.sec.domain.model.WorkflowValidationException
import com.sec.domain.port.ActionDispatcherPort
import com.sec.domain.port.ActionResult
import com.sec.domain.port.DefinitionRepository
import com.sec.domain.port.ExecutionRepository
import com.sec.domain.port.HumanTask
import com.sec.domain.port.HumanTaskRepository
import com.sec.domain.port.NoOpSagaMetrics
import com.sec.domain.port.SagaMetricsPort
import com.sec.domain.port.SignalRepository
import com.sec.domain.port.TaskQueueRepository
import com.sec.domain.port.WorkflowTask
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.slf4j.LoggerFactory
import java.time.Instant

class SagaEngine(
    private val executionRepository: ExecutionRepository,
    private val actionDispatcher: ActionDispatcherPort,
    private val conditionEvaluator: ConditionEvaluator,
    private val compensationEngine: CompensationEngine,
    private val metrics: SagaMetricsPort = NoOpSagaMetrics,
    private val leaseHeartbeatIntervalMs: Long = 20_000L,
    private val taskQueueRepository: TaskQueueRepository? = null,
    private val definitionRepository: DefinitionRepository? = null,
    private val humanTaskRepository: HumanTaskRepository? = null,
    private val signalRepository: SignalRepository? = null
) {
    private val logger = LoggerFactory.getLogger(SagaEngine::class.java)

    suspend fun runFromCurrentState(
        initialExecution: Execution,
        definition: WorkflowDefinition
    ): Execution {
        var current = initialExecution
        org.slf4j.MDC.put("executionId", current.id.toString())
        try {

        while (!current.status.isTerminal() && current.status != ExecutionStatus.WAITING_ASYNC) {
            val node = definition.states[current.currentState]
                ?: throw WorkflowValidationException(
                    "State '${current.currentState}' not found in workflow '${definition.name}'"
                )

            when (node.type) {
                StateType.END -> {
                    val finalStatus = node.terminalStatus ?: ExecutionStatus.COMPLETED
                    val eventType = if (finalStatus == ExecutionStatus.COMPLETED) {
                        EventType.WORKFLOW_COMPLETED
                    } else {
                        EventType.WORKFLOW_FAILED
                    }
                    current = executionRepository.updateAndAppendEvent(
                        execution = current.copy(
                            status = finalStatus,
                            timeoutAt = null,
                            updatedAt = Instant.now()
                        ),
                        stateName = node.name,
                        eventType = eventType,
                        payload = current.contextData
                    )
                    logger.info(
                        "Workflow executionId={} reached terminal state={} status={}",
                        current.id, node.name, finalStatus
                    )
                    metrics.recordExecutionFinished(definition.name, finalStatus.name)
                    return current
                }

                StateType.TASK -> {
                    val queueName = node.action?.taskQueue
                    if (queueName != null && taskQueueRepository != null) {
                        val task = WorkflowTask(
                            tenantId = current.tenantId,
                            queueName = queueName,
                            executionId = current.id,
                            stateName = node.name,
                            payload = current.contextData
                        )
                        taskQueueRepository.enqueue(task)
                        val timeoutAt = Instant.now().plusMillis(node.action.timeoutMs)
                        current = executionRepository.updateAndAppendEvent(
                            execution = current.copy(
                                status = ExecutionStatus.WAITING_ASYNC,
                                timeoutAt = timeoutAt,
                                updatedAt = Instant.now()
                            ),
                            stateName = node.name,
                            eventType = EventType.ASYNC_WAITING,
                            payload = buildJsonObject {
                                put("task_queue", JsonPrimitive(queueName))
                                put("task_id", JsonPrimitive(task.id.toString()))
                                put("timeout_at", JsonPrimitive(timeoutAt.toString()))
                            }
                        )
                        return current
                    }

                    current = executeStepActionIfPresent(current, node, definition)
                        ?: return executionRepository.findById(current.id) ?: current

                    if (current.status.isTerminal() || current.status == ExecutionStatus.COMPENSATING) {
                        return current
                    }

                    val target = resolveNextTarget(node, current.contextData)
                    if (target == null || target == WorkflowDefinition.COMPENSATE_TARGET) {
                        val reason = if (target == null) {
                            "No transition condition matched in state '${node.name}'"
                        } else {
                            "Transitioned to COMPENSATE from state '${node.name}'"
                        }
                        return compensationEngine.compensate(current, definition, reason)
                    }

                    current = current.copy(
                        currentState = target,
                        updatedAt = Instant.now()
                    )
                }

                StateType.TIMER -> {
                    val wakeAt = Instant.now().plusMillis(node.durationMs ?: 60_000L)
                    current = executionRepository.updateAndAppendEvent(
                        execution = current.copy(
                            status = ExecutionStatus.WAITING_ASYNC,
                            timeoutAt = wakeAt,
                            updatedAt = Instant.now()
                        ),
                        stateName = node.name,
                        eventType = EventType.ASYNC_WAITING,
                        payload = buildJsonObject {
                            put("timer_wake_at", JsonPrimitive(wakeAt.toString()))
                        }
                    )
                    logger.info("Workflow executionId={} sleeping in timer state={} wakeAt={}", current.id, node.name, wakeAt)
                    return current
                }

                StateType.CHILD_WORKFLOW -> {
                    current = executeChildWorkflow(current, node, definition)
                    if (current.status.isTerminal() ||
                        current.status == ExecutionStatus.COMPENSATING ||
                        current.status == ExecutionStatus.WAITING_ASYNC
                    ) {
                        return current
                    }
                    val target = resolveNextTarget(node, current.contextData)
                    if (target == null || target == WorkflowDefinition.COMPENSATE_TARGET) {
                        return compensationEngine.compensate(current, definition, "Child workflow transition triggered compensation in '${node.name}'")
                    }
                    current = current.copy(currentState = target, updatedAt = Instant.now())
                }

                StateType.MAP -> {
                    current = executeMapFanOut(current, node, definition)
                    if (current.status.isTerminal() || current.status == ExecutionStatus.COMPENSATING) {
                        return current
                    }
                    val target = resolveNextTarget(node, current.contextData)
                    if (target == null || target == WorkflowDefinition.COMPENSATE_TARGET) {
                        return compensationEngine.compensate(current, definition, "Map fan-out transition triggered compensation in '${node.name}'")
                    }
                    current = current.copy(currentState = target, updatedAt = Instant.now())
                }

                StateType.PARALLEL -> {
                    current = executeParallelBranches(current, node, definition)
                        ?: return executionRepository.findById(current.id) ?: current

                    if (current.status.isTerminal() || current.status == ExecutionStatus.COMPENSATING) {
                        return current
                    }

                    val target = resolveNextTarget(node, current.contextData)
                    if (target == null || target == WorkflowDefinition.COMPENSATE_TARGET) {
                        val reason = if (target == null) {
                            "No transition condition matched in parallel state '${node.name}'"
                        } else {
                            "Transitioned to COMPENSATE from parallel state '${node.name}'"
                        }
                        return compensationEngine.compensate(current, definition, reason)
                    }

                    current = current.copy(
                        currentState = target,
                        updatedAt = Instant.now()
                    )
                }

                StateType.HUMAN_TASK -> {
                    val spec = node.humanTask
                    val slaExpiresAt = spec?.slaMs?.let { Instant.now().plusMillis(it) }
                    val schemaObj = spec?.formSchemaJson?.let { raw ->
                        runCatching {
                            kotlinx.serialization.json.Json.decodeFromString(JsonObject.serializer(), raw)
                        }.getOrNull()
                    } ?: JsonObject(emptyMap())
                    val task = HumanTask(
                        tenantId = current.tenantId,
                        executionId = current.id,
                        stateName = node.name,
                        title = spec?.title ?: "Approval Required: ${node.name}",
                        assignee = spec?.assignee,
                        candidateGroups = spec?.candidateGroups.orEmpty(),
                        formSchema = schemaObj,
                        slaExpiresAt = slaExpiresAt
                    )
                    humanTaskRepository?.create(task)
                    current = executionRepository.updateAndAppendEvent(
                        execution = current.copy(
                            status = ExecutionStatus.WAITING_ASYNC,
                            timeoutAt = slaExpiresAt,
                            updatedAt = Instant.now()
                        ),
                        stateName = node.name,
                        eventType = EventType.ASYNC_WAITING,
                        payload = buildJsonObject {
                            put("human_task_id", JsonPrimitive(task.id.toString()))
                            put("title", JsonPrimitive(task.title))
                            slaExpiresAt?.let { put("sla_expires_at", JsonPrimitive(it.toString())) }
                        }
                    )
                    logger.info("Workflow executionId={} waiting for human_task id={} state={}", current.id, task.id, node.name)
                    return current
                }

                StateType.ASYNC_WAIT -> {
                    val afterAction = executeStepActionIfPresent(current, node, definition)
                        ?: return executionRepository.findById(current.id) ?: current

                    if (afterAction.status.isTerminal() || afterAction.status == ExecutionStatus.COMPENSATING) {
                        return afterAction
                    }

                    val bufferedSignal = signalRepository?.consumeNextSignal(
                        tenantId = afterAction.tenantId,
                        correlationId = afterAction.correlationId,
                        signalName = node.name
                    )
                    if (bufferedSignal != null) {
                        val merged = JsonMerge.merge(afterAction.contextData, bufferedSignal.payload)
                        val signaled = executionRepository.updateAndAppendEvent(
                            execution = afterAction.copy(
                                contextData = merged,
                                timeoutAt = null,
                                updatedAt = Instant.now()
                            ),
                            stateName = node.name,
                            eventType = EventType.ASYNC_RESUMED,
                            payload = bufferedSignal.payload
                        )
                        val target = resolveNextTarget(node, signaled.contextData)
                        if (target == null || target == WorkflowDefinition.COMPENSATE_TARGET) {
                            return compensationEngine.compensate(signaled, definition, "Buffered signal in '${node.name}' triggered compensation")
                        }
                        current = signaled.copy(currentState = target, updatedAt = Instant.now())
                        continue
                    }

                    val timeoutAt = Instant.now().plusMillis(node.timeoutMs ?: 30_000L)
                    current = executionRepository.updateAndAppendEvent(
                        execution = afterAction.copy(
                            status = ExecutionStatus.WAITING_ASYNC,
                            timeoutAt = timeoutAt,
                            updatedAt = Instant.now()
                        ),
                        stateName = node.name,
                        eventType = EventType.ASYNC_WAITING,
                        payload = buildJsonObject {
                            put("timeout_at", JsonPrimitive(timeoutAt.toString()))
                        }
                    )
                    logger.info(
                        "Workflow executionId={} paused in async_wait state={} timeoutAt={}",
                        current.id, node.name, timeoutAt
                    )
                    return current
                }
            }
        }

        return current
        } finally {
            org.slf4j.MDC.remove("executionId")
        }
    }

    suspend fun resume(
        execution: Execution,
        definition: WorkflowDefinition,
        eventName: String,
        data: JsonObject,
        idempotencyKey: String? = null
    ): Execution {
        if (execution.status != ExecutionStatus.WAITING_ASYNC) {
            throw InvalidExecutionStateException(
                "Execution '${execution.id}' cannot be resumed from status '${execution.status}'"
            )
        }

        val node = definition.states[execution.currentState]
            ?: throw WorkflowValidationException(
                "State '${execution.currentState}' not found in workflow '${definition.name}'"
            )

        val eventOverlay = JsonMerge.merge(
            data,
            buildJsonObject { put("event", JsonPrimitive(eventName)) }
        )
        val mergedContext = JsonMerge.merge(execution.contextData, eventOverlay)

        val resumed = executionRepository.resumeWithIdempotency(
            execution = execution.copy(
                status = ExecutionStatus.RUNNING,
                contextData = mergedContext,
                timeoutAt = null,
                updatedAt = Instant.now()
            ),
            stateName = node.name,
            payload = eventOverlay,
            idempotencyKey = idempotencyKey
        ) ?: return executionRepository.findById(execution.id) ?: execution

        val target = resolveNextTarget(node, resumed.contextData)
        if (target == null || target == WorkflowDefinition.COMPENSATE_TARGET) {
            val reason = "Resume event '$eventName' in state '${node.name}' triggered compensation"
            return compensationEngine.compensate(resumed, definition, reason)
        }

        return runFromCurrentState(
            initialExecution = resumed.copy(currentState = target, updatedAt = Instant.now()),
            definition = definition
        )
    }

    suspend fun handleTimeout(
        execution: Execution,
        definition: WorkflowDefinition
    ): Execution {
        if (execution.status.isTerminal()) {
            throw InvalidExecutionStateException(
                "Execution '${execution.id}' cannot time out from terminal status '${execution.status}'"
            )
        }

        val node = definition.states[execution.currentState]
            ?: throw WorkflowValidationException(
                "State '${execution.currentState}' not found in workflow '${definition.name}'"
            )

        val timedOut = executionRepository.updateAndAppendEvent(
            execution = execution.copy(
                status = ExecutionStatus.RUNNING,
                timeoutAt = null,
                updatedAt = Instant.now()
            ),
            stateName = node.name,
            eventType = EventType.TIMED_OUT,
            payload = buildJsonObject {
                put("timed_out_state", JsonPrimitive(node.name))
            }
        )

        val onTimeout = when (node.type) {
            StateType.TIMER -> node.onTimeout ?: node.transitions.firstOrNull()?.target ?: WorkflowDefinition.COMPENSATE_TARGET
            StateType.HUMAN_TASK -> node.humanTask?.onSlaBreach ?: node.onTimeout ?: WorkflowDefinition.COMPENSATE_TARGET
            else -> node.onTimeout ?: WorkflowDefinition.COMPENSATE_TARGET
        }
        if (onTimeout == WorkflowDefinition.COMPENSATE_TARGET) {
            return compensationEngine.compensate(
                execution = timedOut,
                definition = definition,
                reason = "Timeout expired in ${node.type.name.lowercase()} state '${node.name}'"
            )
        }

        return runFromCurrentState(
            initialExecution = timedOut.copy(currentState = onTimeout, updatedAt = Instant.now()),
            definition = definition
        )
    }

    suspend fun recoverStuck(
        execution: Execution,
        definition: WorkflowDefinition
    ): Execution {
        if (execution.status.isTerminal() || execution.status == ExecutionStatus.WAITING_ASYNC) {
            return execution
        }
        logger.warn(
            "Recovering stuck executionId={} status={} state={}",
            execution.id, execution.status, execution.currentState
        )
        return compensationEngine.compensate(
            execution = execution,
            definition = definition,
            reason = "Recovered stuck execution from status '${execution.status}' in state '${execution.currentState}'"
        )
    }

    private suspend fun executeParallelBranches(
        execution: Execution,
        node: StateNode,
        definition: WorkflowDefinition
    ): Execution? {
        val results = coroutineScope {
            val heartbeatJob = launch {
                var consecutiveErrors = 0
                while (isActive) {
                    delay(leaseHeartbeatIntervalMs)
                    val ok = try {
                        val renewed = executionRepository.renewLease(execution.id, execution.version)
                        consecutiveErrors = 0
                        renewed
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        consecutiveErrors++
                        logger.warn(
                            "Lease renewal failed ({}/2) for executionId={}: {}",
                            consecutiveErrors, execution.id, e.message
                        )
                        consecutiveErrors < 2
                    }
                    if (!ok) {
                        throw OptimisticLockException("Lease lost during step for executionId=${execution.id}")
                    }
                }
            }
            try {
                node.branches.mapIndexed { idx, branch ->
                    async {
                        idx to actionDispatcher.dispatch(
                            action = branch,
                            executionId = execution.id,
                            idempotencyKey = "${execution.id}:${node.name}:branch-$idx:v${execution.version}",
                            traceId = execution.traceId,
                            payload = execution.contextData,
                            fencingToken = execution.version
                        )
                    }
                }.awaitAll()
            } finally {
                heartbeatJob.cancel()
            }
        }

        var currentExec = execution
        val successes = results.filter { it.second is ActionResult.Success }
        val firstFailure = results.mapNotNull { it.second as? ActionResult.Failure }.firstOrNull()

        if (successes.isNotEmpty()) {
            val overlays = successes.map { (it.second as ActionResult.Success).body }
            val mergedContext = JsonMerge.mergeAll(currentExec.contextData, overlays)
            currentExec = currentExec.copy(contextData = mergedContext, updatedAt = Instant.now())

            // Persist STEP_OK for individual branches that define compensation (or on partial failure)
            for ((idx, res) in successes) {
                val branchSpec = node.branches[idx]
                if (branchSpec.compensation != null) {
                    currentExec = executionRepository.updateAndAppendEvent(
                        execution = currentExec,
                        stateName = "${node.name}:branch-$idx",
                        eventType = EventType.STEP_OK,
                        payload = (res as ActionResult.Success).body
                    )
                }
            }
        }

        if (firstFailure != null) {
            val failurePayload = buildJsonObject {
                put("error", JsonPrimitive(firstFailure.errorMessage))
                firstFailure.statusCode?.let { put("status_code", JsonPrimitive(it)) }
            }
            val failed = executionRepository.updateAndAppendEvent(
                execution = currentExec.copy(updatedAt = Instant.now()),
                stateName = node.name,
                eventType = EventType.STEP_FAILED,
                payload = failurePayload
            )
            compensationEngine.compensate(
                execution = failed,
                definition = definition,
                reason = "Parallel branch in '${node.name}' failed: ${firstFailure.errorMessage}"
            )
            return null
        }

        val aggregatedOverlay = JsonMerge.mergeAll(
            JsonObject(emptyMap()),
            successes.map { (it.second as ActionResult.Success).body }
        )

        return executionRepository.updateAndAppendEvent(
            execution = currentExec.copy(updatedAt = Instant.now()),
            stateName = node.name,
            eventType = EventType.STEP_OK,
            payload = aggregatedOverlay
        )
    }

    private suspend fun executeStepActionIfPresent(
        execution: Execution,
        node: StateNode,
        definition: WorkflowDefinition
    ): Execution? {
        val action = node.action ?: return executionRepository.updateAndAppendEvent(
            execution = execution.copy(updatedAt = Instant.now()),
            stateName = node.name,
            eventType = EventType.STEP_OK,
            payload = JsonObject(emptyMap())
        )

        val idempotencyKey = "${execution.id}:${node.name}:v${execution.version}"
        val startMs = System.currentTimeMillis()
        val result = coroutineScope {
            val heartbeatJob = launch {
                var consecutiveErrors = 0
                while (isActive) {
                    delay(leaseHeartbeatIntervalMs)
                    val ok = try {
                        val renewed = executionRepository.renewLease(execution.id, execution.version)
                        consecutiveErrors = 0
                        renewed
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        consecutiveErrors++
                        logger.warn(
                            "Lease renewal failed ({}/2) for executionId={}: {}",
                            consecutiveErrors, execution.id, e.message
                        )
                        consecutiveErrors < 2
                    }
                    if (!ok) {
                        throw OptimisticLockException("Lease lost during step for executionId=${execution.id}")
                    }
                }
            }
            try {
                actionDispatcher.dispatch(
                    action = action,
                    executionId = execution.id,
                    idempotencyKey = idempotencyKey,
                    traceId = execution.traceId,
                    payload = execution.contextData,
                    fencingToken = execution.version
                )
            } finally {
                heartbeatJob.cancel()
            }
        }
        metrics.recordStepDuration(definition.name, node.name, System.currentTimeMillis() - startMs)
        return when (result) {
            is ActionResult.Success -> {
                val mergedContext = JsonMerge.merge(execution.contextData, result.body)
                executionRepository.updateAndAppendEvent(
                    execution = execution.copy(
                        contextData = mergedContext,
                        updatedAt = Instant.now()
                    ),
                    stateName = node.name,
                    eventType = EventType.STEP_OK,
                    payload = result.body
                )
            }

            is ActionResult.Failure -> {
                val failurePayload = buildJsonObject {
                    put("error", JsonPrimitive(result.errorMessage))
                    result.statusCode?.let { put("status_code", JsonPrimitive(it)) }
                }
                val failed = executionRepository.updateAndAppendEvent(
                    execution = execution.copy(updatedAt = Instant.now()),
                    stateName = node.name,
                    eventType = EventType.STEP_FAILED,
                    payload = failurePayload
                )
                compensationEngine.compensate(
                    execution = failed,
                    definition = definition,
                    reason = "Step '${node.name}' failed: ${result.errorMessage}"
                )
                null
            }
        }
    }

    private fun resolveNextTarget(node: StateNode, contextData: JsonObject): String? {
        if (node.transitions.isEmpty()) return null
        val prepared = if (node.transitions.any { it.condition != null }) {
            conditionEvaluator.preparePayload(contextData)
        } else {
            emptyMap()
        }
        for (transition in node.transitions) {
            val condition = transition.condition
            if (condition == null || conditionEvaluator.evaluatePrepared(condition, prepared)) {
                return transition.target
            }
        }
        return null
    }

    private suspend fun executeChildWorkflow(
        execution: Execution,
        node: StateNode,
        definition: WorkflowDefinition
    ): Execution {
        val childName = node.childWorkflow
            ?: throw WorkflowValidationException("child_workflow state '${node.name}' missing child_workflow")
        val defRepo = definitionRepository
            ?: throw IllegalStateException("DefinitionRepository is required for child_workflow execution")
        val childDef = defRepo.findLatest(childName)
            ?: throw WorkflowNotFoundException("Child workflow '$childName' not found")

        val now = Instant.now()
        val childId = UuidV7.generate()
        val childExec = Execution(
            id = childId,
            workflowName = childDef.name,
            workflowVersion = childDef.version,
            idempotencyKey = "${execution.id}:${node.name}:child:v${execution.version}",
            correlationId = "${execution.correlationId}:${node.name}",
            currentState = childDef.initialState,
            status = ExecutionStatus.RUNNING,
            contextData = execution.contextData,
            traceId = execution.traceId,
            tenantId = execution.tenantId,
            version = 1L,
            createdAt = now,
            updatedAt = now,
            parentExecutionId = execution.id,
            parentStateName = node.name
        )
        val initialEvent = ExecutionEvent(
            id = UuidV7.generate(),
            executionId = childId,
            sequenceNum = 1,
            stateName = childDef.initialState,
            eventType = EventType.WORKFLOW_STARTED,
            payload = execution.contextData,
            createdAt = now
        )
        val persistedChild = executionRepository.create(childExec, initialEvent)
        val childResult = if (persistedChild.status == ExecutionStatus.RUNNING) {
            coroutineScope {
                val heartbeatJob = launch {
                    var consecutiveErrors = 0
                    while (isActive) {
                        delay(leaseHeartbeatIntervalMs)
                        val ok = try {
                            val renewed = executionRepository.renewLease(execution.id, execution.version)
                            consecutiveErrors = 0
                            renewed
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            consecutiveErrors++
                            consecutiveErrors < 2
                        }
                        if (!ok) throw OptimisticLockException("Lease lost during child_workflow executionId=${execution.id}")
                    }
                }
                try {
                    runFromCurrentState(persistedChild, childDef)
                } finally {
                    heartbeatJob.cancel()
                }
            }
        } else {
            persistedChild
        }

        if (childResult.status == ExecutionStatus.WAITING_ASYNC) {
            return executionRepository.updateAndAppendEvent(
                execution = execution.copy(
                    status = ExecutionStatus.WAITING_ASYNC,
                    timeoutAt = childResult.timeoutAt,
                    updatedAt = Instant.now()
                ),
                stateName = node.name,
                eventType = EventType.ASYNC_WAITING,
                payload = buildJsonObject {
                    put("child_execution_id", JsonPrimitive(childResult.id.toString()))
                    put("child_status", JsonPrimitive(childResult.status.name))
                }
            )
        }

        if (childResult.status != ExecutionStatus.COMPLETED) {
            val failed = executionRepository.updateAndAppendEvent(
                execution = execution.copy(updatedAt = Instant.now()),
                stateName = node.name,
                eventType = EventType.STEP_FAILED,
                payload = buildJsonObject {
                    put("child_execution_id", JsonPrimitive(childResult.id.toString()))
                    put("child_status", JsonPrimitive(childResult.status.name))
                }
            )
            return compensationEngine.compensate(
                failed,
                definition,
                "Child workflow '$childName' ended with status '${childResult.status}'"
            )
        }

        val overlay = buildJsonObject {
            put("child_execution_id", JsonPrimitive(childResult.id.toString()))
            put("child_result", childResult.contextData)
        }
        val merged = JsonMerge.merge(execution.contextData, overlay)
        return executionRepository.updateAndAppendEvent(
            execution = execution.copy(contextData = merged, updatedAt = Instant.now()),
            stateName = node.name,
            eventType = EventType.STEP_OK,
            payload = overlay
        )
    }

    private suspend fun executeMapFanOut(
        execution: Execution,
        node: StateNode,
        definition: WorkflowDefinition
    ): Execution {
        val itemsPath = node.itemsPath
            ?: throw WorkflowValidationException("map state '${node.name}' missing items_path")
        val itemsEl = extractJsonPath(execution.contextData, itemsPath)
        val items = (itemsEl as? JsonArray)
            ?: throw WorkflowValidationException("map state '${node.name}' items_path '$itemsPath' did not resolve to a JSON array")

        val action = node.action
            ?: throw WorkflowValidationException("map state '${node.name}' currently requires an action spec")

        val sem = Semaphore((node.maxConcurrency ?: 8).coerceIn(1, 64))
        val results = coroutineScope {
            val heartbeatJob = launch {
                var consecutiveErrors = 0
                while (isActive) {
                    delay(leaseHeartbeatIntervalMs)
                    val ok = try {
                        val renewed = executionRepository.renewLease(execution.id, execution.version)
                        consecutiveErrors = 0
                        renewed
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        consecutiveErrors++
                        consecutiveErrors < 2
                    }
                    if (!ok) throw OptimisticLockException("Lease lost during map fan-out executionId=${execution.id}")
                }
            }
            try {
                items.mapIndexed { idx, elem ->
                    async {
                        sem.withPermit {
                            val itemPayload = JsonMerge.merge(
                                execution.contextData,
                                buildJsonObject {
                                    put("item", elem)
                                    put("index", JsonPrimitive(idx))
                                }
                            )
                            idx to actionDispatcher.dispatch(
                                action = action,
                                executionId = execution.id,
                                idempotencyKey = "${execution.id}:${node.name}:map-$idx:v${execution.version}",
                                traceId = execution.traceId,
                                payload = itemPayload,
                                fencingToken = execution.version
                            )
                        }
                    }
                }.awaitAll()
            } finally {
                heartbeatJob.cancel()
            }
        }

        val failed = results.firstOrNull { it.second is ActionResult.Failure }
        if (failed != null) {
            val err = failed.second as ActionResult.Failure
            val failurePayload = buildJsonObject {
                put("failed_index", JsonPrimitive(failed.first))
                put("error", JsonPrimitive(err.errorMessage))
            }
            val updated = executionRepository.updateAndAppendEvent(
                execution = execution.copy(updatedAt = Instant.now()),
                stateName = node.name,
                eventType = EventType.STEP_FAILED,
                payload = failurePayload
            )
            return compensationEngine.compensate(
                updated,
                definition,
                "Map item #${failed.first} in '${node.name}' failed: ${err.errorMessage}"
            )
        }

        val mapResults = JsonArray(
            results.map { (it.second as ActionResult.Success).body }
        )
        val overlay = buildJsonObject { put("map_results", mapResults) }
        val merged = JsonMerge.merge(execution.contextData, overlay)
        return executionRepository.updateAndAppendEvent(
            execution = execution.copy(contextData = merged, updatedAt = Instant.now()),
            stateName = node.name,
            eventType = EventType.STEP_OK,
            payload = overlay
        )
    }

    private fun extractJsonPath(root: JsonObject, path: String): JsonElement? {
        var curr: JsonElement = root
        for (segment in path.split('.')) {
            curr = (curr as? JsonObject)?.get(segment) ?: return null
        }
        return curr
    }
}
