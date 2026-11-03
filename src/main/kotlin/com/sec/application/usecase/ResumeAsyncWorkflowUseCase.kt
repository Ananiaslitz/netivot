package com.sec.application.usecase

import com.sec.domain.engine.SagaEngine
import com.sec.domain.model.Execution
import com.sec.domain.model.ExecutionNotFoundException
import com.sec.domain.model.WorkflowNotFoundException
import com.sec.domain.port.DefinitionRepository
import com.sec.domain.port.ExecutionRepository
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.json.JsonObject

class ResumeAsyncWorkflowUseCase(
    private val definitionRepository: DefinitionRepository,
    private val executionRepository: ExecutionRepository,
    private val sagaEngine: SagaEngine,
    private val executionSemaphore: Semaphore = Semaphore(64)
) {
    suspend fun execute(
        correlationId: String,
        event: String,
        data: JsonObject,
        idempotencyKey: String? = null,
        tenantId: String? = null
    ): Execution {
        val execution = executionRepository.findByCorrelationId(correlationId)
            ?: throw ExecutionNotFoundException("Execution with correlationId '$correlationId' not found")

        if (tenantId != null && execution.tenantId != tenantId) {
            throw ExecutionNotFoundException("Execution with correlationId '$correlationId' not found")
        }

        if (!idempotencyKey.isNullOrBlank()) {
            val isNew = executionRepository.tryRecordResumeIdempotency(idempotencyKey, execution.id)
            if (!isNew) {
                return execution
            }
        }

        val definition = definitionRepository.findByNameAndVersion(
            name = execution.workflowName,
            version = execution.workflowVersion
        ) ?: throw WorkflowNotFoundException(
            "Workflow '${execution.workflowName}' version '${execution.workflowVersion}' not found"
        )

        return executionSemaphore.withPermit {
            sagaEngine.resume(execution, definition, event, data)
        }
    }
}
