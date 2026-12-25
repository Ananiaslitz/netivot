package com.sec.domain.engine

import com.sec.domain.model.ActionSpec
import com.sec.domain.model.EventType
import com.sec.domain.model.Execution
import com.sec.domain.model.ExecutionStatus
import com.sec.domain.model.OptimisticLockException
import com.sec.domain.model.WorkflowDefinition
import com.sec.domain.port.ActionDispatcherPort
import com.sec.domain.port.ActionResult
import com.sec.domain.port.ExecutionRepository
import com.sec.domain.port.NoOpSagaMetrics
import com.sec.domain.port.SagaMetricsPort
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import org.slf4j.LoggerFactory
import java.time.Instant

class CompensationEngine(
    private val executionRepository: ExecutionRepository,
    private val actionDispatcher: ActionDispatcherPort,
    private val metrics: SagaMetricsPort = NoOpSagaMetrics,
    private val leaseHeartbeatIntervalMs: Long = 20_000L
) {
    private val logger = LoggerFactory.getLogger(CompensationEngine::class.java)

    suspend fun compensate(
        execution: Execution,
        definition: WorkflowDefinition,
        reason: String
    ): Execution {
        logger.warn(
            "Starting LIFO compensation for executionId={} workflow={} reason={}",
            execution.id, definition.name, reason
        )

        val reasonPayload = buildJsonObject { put("reason", JsonPrimitive(reason)) }
        var current = executionRepository.updateAndAppendEvent(
            execution = execution.copy(
                status = ExecutionStatus.COMPENSATING,
                timeoutAt = null,
                updatedAt = Instant.now()
            ),
            stateName = execution.currentState,
            eventType = EventType.COMPENSATION_STARTED,
            payload = reasonPayload
        )

        val allEvents = executionRepository.findEvents(execution.id)
        val compensatedStepKeys = allEvents
            .filter { it.eventType == EventType.COMPENSATED && it.payload.isNotEmpty() }
            .map { ev ->
                val seq = (ev.payload["compensated_seq"] as? JsonPrimitive)?.intOrNull
                if (seq != null) "${ev.stateName}:$seq" else ev.stateName
            }
            .toSet()

        val completedSteps = executionRepository.findCompletedStepsDescending(execution.id)
        val stepCounts = completedSteps.groupingBy { it.stateName }.eachCount()

        for (stepEvent in completedSteps) {
            val stepKey = "${stepEvent.stateName}:${stepEvent.sequenceNum}"
            if (stepKey in compensatedStepKeys || stepEvent.stateName in compensatedStepKeys) {
                logger.info("Skipping already compensated step '{}' (seq={}) for executionId={}", stepEvent.stateName, stepEvent.sequenceNum, execution.id)
                continue
            }

            val compensationAction = resolveCompensationAction(definition, stepEvent.stateName) ?: continue
            val idempotencyKey = if ((stepCounts[stepEvent.stateName] ?: 1) > 1) {
                "${execution.id}:${stepEvent.stateName}:${stepEvent.sequenceNum}:compensate"
            } else {
                "${execution.id}:${stepEvent.stateName}:compensate"
            }

            logger.info(
                "Dispatching compensation for executionId={} state={} idempotencyKey={}",
                execution.id, stepEvent.stateName, idempotencyKey
            )

            when (
                val result = coroutineScope {
                    val heartbeatJob = launch {
                        var consecutiveErrors = 0
                        while (isActive) {
                            delay(leaseHeartbeatIntervalMs)
                            val ok = try {
                                val renewed = executionRepository.renewLease(current.id, current.version)
                                consecutiveErrors = 0
                                renewed
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                consecutiveErrors++
                                logger.warn(
                                    "Compensation lease renewal failed ({}/2) for executionId={}: {}",
                                    consecutiveErrors, current.id, e.message
                                )
                                consecutiveErrors < 2
                            }
                            if (!ok) {
                                throw OptimisticLockException("Lease lost during compensation for executionId=${current.id} version=${current.version}")
                            }
                        }
                    }
                    try {
                        actionDispatcher.dispatch(
                            action = compensationAction,
                            executionId = execution.id,
                            idempotencyKey = idempotencyKey,
                            traceId = current.traceId,
                            payload = current.contextData,
                            fencingToken = current.version
                        )
                    } finally {
                        heartbeatJob.cancel()
                    }
                }
            ) {
                is ActionResult.Success -> {
                    val mergedContext = JsonMerge.merge(current.contextData, result.body)
                    val auditPayload = JsonMerge.merge(
                        result.body,
                        buildJsonObject { put("compensated_seq", JsonPrimitive(stepEvent.sequenceNum)) }
                    )
                    current = executionRepository.updateAndAppendEvent(
                        execution = current.copy(
                            contextData = mergedContext,
                            updatedAt = Instant.now()
                        ),
                        stateName = stepEvent.stateName,
                        eventType = EventType.COMPENSATED,
                        payload = auditPayload
                    )
                }

                is ActionResult.Failure -> {
                    val errorPayload = buildJsonObject {
                        put("error", JsonPrimitive(result.errorMessage))
                        result.statusCode?.let { put("status_code", JsonPrimitive(it)) }
                    }
                    logger.error(
                        "Compensation failed for executionId={} state={} error={}",
                        execution.id, stepEvent.stateName, result.errorMessage
                    )
                    metrics.recordCompensation(definition.name, ExecutionStatus.COMPENSATION_FAILED.name)
                    return executionRepository.updateAndAppendEvent(
                        execution = current.copy(
                            status = ExecutionStatus.COMPENSATION_FAILED,
                            updatedAt = Instant.now()
                        ),
                        stateName = stepEvent.stateName,
                        eventType = EventType.COMPENSATION_FAILED,
                        payload = errorPayload
                    )
                }
            }
        }

        metrics.recordCompensation(definition.name, ExecutionStatus.COMPENSATED.name)
        return executionRepository.updateAndAppendEvent(
            execution = current.copy(
                status = ExecutionStatus.COMPENSATED,
                updatedAt = Instant.now()
            ),
            stateName = current.currentState,
            eventType = EventType.COMPENSATED,
            payload = buildJsonObject { put("status", JsonPrimitive("ALL_COMPENSATED")) }
        )
    }

    private fun resolveCompensationAction(definition: WorkflowDefinition, stateName: String): ActionSpec? {
        definition.states[stateName]?.compensation?.let { return it }
        val marker = ":branch-"
        val idx = stateName.indexOf(marker)
        if (idx > 0) {
            val parentState = stateName.substring(0, idx)
            val branchIndex = stateName.substring(idx + marker.length).toIntOrNull() ?: return null
            return definition.states[parentState]?.branches?.getOrNull(branchIndex)?.compensation
        }
        return null
    }
}
