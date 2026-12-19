package com.sec.application.usecase

import com.sec.domain.engine.CompensationEngine
import com.sec.domain.engine.SagaEngine
import com.sec.domain.model.Execution
import com.sec.domain.model.ExecutionNotFoundException
import com.sec.domain.model.ExecutionStatus
import com.sec.domain.model.InvalidExecutionStateException
import com.sec.domain.model.WorkflowNotFoundException
import com.sec.domain.port.DefinitionRepository
import com.sec.domain.port.ExecutionRepository
import java.time.Instant
import java.util.UUID

class AdminOperationsUseCase(
    private val definitionRepository: DefinitionRepository,
    private val executionRepository: ExecutionRepository,
    private val sagaEngine: SagaEngine,
    private val compensationEngine: CompensationEngine
) {
    suspend fun listExecutions(
        status: ExecutionStatus? = null,
        workflowName: String? = null,
        tenantId: String? = null,
        query: String? = null,
        limit: Int = 50,
        offset: Int = 0
    ): List<Execution> {
        return executionRepository.listExecutions(status, workflowName, tenantId, query, limit, offset)
    }

    suspend fun getStats(
        workflowName: String? = null,
        tenantId: String? = null
    ): Map<ExecutionStatus, Long> {
        return executionRepository.countByStatus(workflowName, tenantId)
    }

    suspend fun forceCompensate(executionId: UUID, reason: String, tenantId: String? = null): Execution {
        val execution = executionRepository.findById(executionId)
            ?: throw ExecutionNotFoundException("Execution '$executionId' not found")

        if (tenantId != null && execution.tenantId != tenantId) {
            throw ExecutionNotFoundException("Execution '$executionId' not found")
        }

        if (execution.status == ExecutionStatus.COMPENSATED) {
            return execution
        }

        val definition = definitionRepository.findByNameAndVersion(
            name = execution.workflowName,
            version = execution.workflowVersion
        ) ?: throw WorkflowNotFoundException(
            "Workflow '${execution.workflowName}' version '${execution.workflowVersion}' not found"
        )

        return compensationEngine.compensate(execution, definition, reason)
    }

    suspend fun retryExecution(executionId: UUID, tenantId: String? = null): Execution {
        val execution = executionRepository.findById(executionId)
            ?: throw ExecutionNotFoundException("Execution '$executionId' not found")

        if (tenantId != null && execution.tenantId != tenantId) {
            throw ExecutionNotFoundException("Execution '$executionId' not found")
        }

        val definition = definitionRepository.findByNameAndVersion(
            name = execution.workflowName,
            version = execution.workflowVersion
        ) ?: throw WorkflowNotFoundException(
            "Workflow '${execution.workflowName}' version '${execution.workflowVersion}' not found"
        )

        return when (execution.status) {
            ExecutionStatus.COMPENSATION_FAILED -> {
                compensationEngine.compensate(execution, definition, "Admin retry of failed compensation")
            }
            ExecutionStatus.FAILED, ExecutionStatus.RUNNING -> {
                val running = execution.copy(status = ExecutionStatus.RUNNING, updatedAt = Instant.now())
                sagaEngine.runFromCurrentState(running, definition)
            }
            else -> throw InvalidExecutionStateException(
                "Execution '$executionId' in status '${execution.status}' cannot be retried"
            )
        }
    }
}
