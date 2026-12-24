package com.sec.application.usecase

import com.sec.domain.engine.SagaEngine
import com.sec.domain.model.Execution
import com.sec.domain.model.ExecutionNotFoundException
import com.sec.domain.model.TenantSlug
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
    private val executionSemaphore: Semaphore = Semaphore(64),
    private val tenantUseCase: TenantUseCase? = null
) {
    suspend fun execute(
        correlationId: String,
        event: String,
        data: JsonObject,
        idempotencyKey: String? = null,
        tenantId: String? = null
    ): Execution {
        val validatedTenant = tenantId?.let {
            val slug = TenantSlug.validate(it)
            tenantUseCase?.ensureActiveTenant(slug)
            slug
        }

        val execution = if (validatedTenant != null) {
            executionRepository.findByCorrelationId(validatedTenant, correlationId)
        } else {
            executionRepository.findByCorrelationId(correlationId)
        } ?: throw ExecutionNotFoundException("Execution with correlationId '$correlationId' not found")

        if (validatedTenant != null && execution.tenantId != validatedTenant) {
            throw ExecutionNotFoundException("Execution with correlationId '$correlationId' not found")
        }

        if (!idempotencyKey.isNullOrBlank() && executionRepository.hasResumeIdempotency(idempotencyKey, execution.id, execution.tenantId)) {
            return execution
        }

        val definition = definitionRepository.findByNameAndVersion(
            name = execution.workflowName,
            version = execution.workflowVersion
        ) ?: throw WorkflowNotFoundException(
            "Workflow '${execution.workflowName}' version '${execution.workflowVersion}' not found"
        )

        return executionSemaphore.withPermit {
            sagaEngine.resume(execution, definition, event, data, idempotencyKey)
        }
    }
}
