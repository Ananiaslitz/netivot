package com.sec.application.usecase

import com.sec.domain.engine.SagaEngine
import com.sec.domain.model.Execution
import com.sec.domain.model.ExecutionNotFoundException
import com.sec.domain.model.WorkflowNotFoundException
import com.sec.domain.port.DefinitionRepository
import com.sec.domain.port.ExecutionRepository
import kotlinx.serialization.json.JsonObject

class ResumeAsyncWorkflowUseCase(
    private val definitionRepository: DefinitionRepository,
    private val executionRepository: ExecutionRepository,
    private val sagaEngine: SagaEngine
) {
    suspend fun execute(
        correlationId: String,
        event: String,
        data: JsonObject,
        idempotencyKey: String? = null
    ): Execution {
        val execution = executionRepository.findByCorrelationId(correlationId)
            ?: throw ExecutionNotFoundException("Execution with correlationId '$correlationId' not found")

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

        return sagaEngine.resume(execution, definition, event, data)
    }
}
