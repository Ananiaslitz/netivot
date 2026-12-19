package com.sec.application.usecase

import com.sec.domain.engine.SagaEngine
import com.sec.domain.port.DefinitionRepository
import com.sec.domain.port.ExecutionRepository
import org.slf4j.LoggerFactory

class ProcessTimeoutsUseCase(
    private val definitionRepository: DefinitionRepository,
    private val executionRepository: ExecutionRepository,
    private val sagaEngine: SagaEngine
) {
    private val logger = LoggerFactory.getLogger(ProcessTimeoutsUseCase::class.java)

    suspend fun processExpired(limit: Int = 50): Int {
        val expiredExecutions = executionRepository.claimExpiredExecutions(limit)
        if (expiredExecutions.isEmpty()) return 0

        logger.info("Claimed {} expired WAITING_ASYNC executions for timeout processing", expiredExecutions.size)

        var processed = 0
        for (execution in expiredExecutions) {
            runCatching {
                val definition = definitionRepository.findByNameAndVersion(
                    name = execution.workflowName,
                    version = execution.workflowVersion
                ) ?: error(
                    "Workflow '${execution.workflowName}' version '${execution.workflowVersion}' not found"
                )
                sagaEngine.handleTimeout(execution, definition)
                processed++
            }.onFailure { err ->
                logger.error(
                    "Failed to process timeout for executionId={}: {}",
                    execution.id, err.message, err
                )
            }
        }
        return processed
    }
}
