package com.sec.application.usecase

import com.sec.domain.engine.CompensationEngine
import com.sec.domain.engine.SagaEngine
import com.sec.domain.model.Execution
import com.sec.domain.model.ExecutionNotFoundException
import com.sec.domain.model.ExecutionStatus
import com.sec.domain.model.InvalidExecutionStateException
import com.sec.domain.model.OutboxMessage
import com.sec.domain.model.WorkflowNotFoundException
import com.sec.domain.port.DefinitionRepository
import com.sec.domain.port.ExecutionRepository
import com.sec.domain.port.OutboxRepository
import java.time.Instant
import java.util.UUID

class AdminOperationsUseCase(
    private val definitionRepository: DefinitionRepository,
    private val executionRepository: ExecutionRepository,
    private val sagaEngine: SagaEngine,
    private val compensationEngine: CompensationEngine,
    private val outboxRepository: OutboxRepository? = null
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

    suspend fun listDeadLetteredOutbox(limit: Int = 50): List<OutboxMessage> {
        return outboxRepository?.listDeadLettered(limit) ?: emptyList()
    }

    suspend fun replayDeadLetteredOutbox(id: UUID? = null, limit: Int = 100): Int {
        return outboxRepository?.replayDeadLettered(id, limit) ?: 0
    }

    suspend fun replayCompensationFailed(
        workflowName: String? = null,
        tenantId: String? = null,
        limit: Int = 50
    ): List<Execution> {
        val failed = executionRepository.listExecutions(
            status = ExecutionStatus.COMPENSATION_FAILED,
            workflowName = workflowName,
            tenantId = tenantId,
            limit = limit.coerceIn(1, 200),
            offset = 0
        )
        return failed.mapNotNull { exec ->
            runCatching { retryExecution(exec.id, tenantId) }.getOrNull()
        }
    }
}
