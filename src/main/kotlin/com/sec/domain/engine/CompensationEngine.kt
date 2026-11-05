package com.sec.domain.engine

import com.sec.domain.model.EventType
import com.sec.domain.model.Execution
import com.sec.domain.model.ExecutionStatus
import com.sec.domain.model.WorkflowDefinition
import com.sec.domain.port.ActionDispatcherPort
import com.sec.domain.port.ActionResult
import com.sec.domain.port.ExecutionRepository
import com.sec.domain.port.NoOpSagaMetrics
import com.sec.domain.port.SagaMetricsPort
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.slf4j.LoggerFactory
import java.time.Instant

class CompensationEngine(
    private val executionRepository: ExecutionRepository,
    private val actionDispatcher: ActionDispatcherPort,
    private val metrics: SagaMetricsPort = NoOpSagaMetrics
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

        val completedSteps = executionRepository.findCompletedStepsDescending(execution.id)
        for (stepEvent in completedSteps) {
            val stateNode = definition.states[stepEvent.stateName] ?: continue
            val compensationAction = stateNode.compensation ?: continue

            val idempotencyKey = "${execution.id}:${stepEvent.stateName}:compensate"
            logger.info(
                "Dispatching compensation for executionId={} state={} idempotencyKey={}",
                execution.id, stepEvent.stateName, idempotencyKey
            )

            when (
                val result = actionDispatcher.dispatch(
                    action = compensationAction,
                    executionId = execution.id,
                    idempotencyKey = idempotencyKey,
                    traceId = current.traceId,
                    payload = current.contextData
                )
            ) {
                is ActionResult.Success -> {
                    val mergedContext = JsonMerge.merge(current.contextData, result.body)
                    current = executionRepository.updateAndAppendEvent(
                        execution = current.copy(
                            contextData = mergedContext,
                            updatedAt = Instant.now()
                        ),
                        stateName = stepEvent.stateName,
                        eventType = EventType.COMPENSATED,
                        payload = result.body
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
}
