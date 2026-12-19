package com.sec.application.usecase

import com.sec.domain.engine.SagaEngine
import com.sec.domain.port.DefinitionRepository
import com.sec.domain.port.ExecutionRepository
import org.slf4j.LoggerFactory

class ProcessStuckExecutionsUseCase(
    private val definitionRepository: DefinitionRepository,
    private val executionRepository: ExecutionRepository,
    private val sagaEngine: SagaEngine
) {
    private val logger = LoggerFactory.getLogger(ProcessStuckExecutionsUseCase::class.java)

    suspend fun recoverStuck(staleThresholdMs: Long = 60_000L, limit: Int = 50): Int {
        val stuckExecutions = executionRepository.claimStuckExecutions(staleThresholdMs, limit)
        if (stuckExecutions.isEmpty()) return 0

        logger.warn("Reaper claimed {} stuck executions for crash recovery", stuckExecutions.size)

        var recovered = 0
        for (execution in stuckExecutions) {
            runCatching {
                val definition = definitionRepository.findByNameAndVersion(
                    name = execution.workflowName,
                    version = execution.workflowVersion
                ) ?: error(
                    "Workflow '${execution.workflowName}' version '${execution.workflowVersion}' not found"
                )
                sagaEngine.recoverStuck(execution, definition)
                recovered++
            }.onFailure { err ->
                logger.error(
                    "Reaper failed to recover stuck executionId={}: {}",
                    execution.id, err.message, err
                )
            }
        }
        return recovered
    }
}
