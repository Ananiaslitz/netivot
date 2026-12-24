package com.sec.application.usecase

import com.sec.domain.engine.InputSchemaValidator
import com.sec.domain.engine.SagaEngine
import com.sec.domain.model.EventType
import com.sec.domain.model.Execution
import com.sec.domain.model.ExecutionEvent
import com.sec.domain.model.ExecutionStatus
import com.sec.domain.model.TenantSlug
import com.sec.domain.model.UuidV7
import com.sec.domain.model.WorkflowNotFoundException
import com.sec.domain.port.DefinitionRepository
import com.sec.domain.port.ExecutionRepository
import com.sec.domain.port.NoOpSagaMetrics
import com.sec.domain.port.SagaMetricsPort
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.time.Instant

data class StartWorkflowResult(
    val execution: Execution,
    val isIdempotentReplay: Boolean
)

class StartWorkflowUseCase(
    private val definitionRepository: DefinitionRepository,
    private val executionRepository: ExecutionRepository,
    private val sagaEngine: SagaEngine,
    private val executionSemaphore: Semaphore = Semaphore(64),
    private val metrics: SagaMetricsPort = NoOpSagaMetrics,
    private val tenantUseCase: TenantUseCase? = null,
    private val featureFlagUseCase: FeatureFlagUseCase? = null
) {
    suspend fun execute(
        workflowName: String,
        idempotencyKey: String,
        correlationId: String?,
        initialPayload: JsonObject,
        traceId: String?,
        tenantId: String = "default"
    ): StartWorkflowResult {
        val validatedTenant = TenantSlug.validate(tenantId)
        tenantUseCase?.ensureActiveTenant(validatedTenant)

        val existing = executionRepository.findByIdempotencyKey(validatedTenant, idempotencyKey)
        if (existing != null) {
            return StartWorkflowResult(execution = existing, isIdempotentReplay = true)
        }

        val resolvedCorrelationId = correlationId?.takeIf { it.isNotBlank() } ?: UuidV7.generate().toString()
        val definition = featureFlagUseCase?.resolveWorkflowDefinition(workflowName, validatedTenant, resolvedCorrelationId)
            ?: definitionRepository.findLatest(workflowName)
            ?: throw WorkflowNotFoundException("Workflow '$workflowName' is not registered")

        InputSchemaValidator.validate(initialPayload, definition.inputSchema)

        val sanitizedPayload = if (initialPayload.containsKey("_flags") || initialPayload.containsKey("_flag_variants")) {
            JsonObject(initialPayload.filterKeys { it != "_flags" && it != "_flag_variants" })
        } else {
            initialPayload
        }

        val now = Instant.now()
        val executionId = UuidV7.generate()
        val detailedFlags = featureFlagUseCase?.resolveFlagsDetailed(validatedTenant, resolvedCorrelationId, sanitizedPayload).orEmpty()
        val effectivePayload = if (detailedFlags.isNotEmpty()) {
            val flagsObj = JsonObject(detailedFlags.mapValues { it.value.value })
            val variantsMap = detailedFlags.mapNotNull { (k, res) ->
                res.variant?.let { k to JsonPrimitive(it) }
            }.toMap()
            detailedFlags.forEach { (k, res) ->
                metrics.recordFlagEvaluation(k, res.variant ?: "default", res.reason)
            }
            val extra = buildMap<String, kotlinx.serialization.json.JsonElement> {
                put("_flags", flagsObj)
                if (variantsMap.isNotEmpty()) put("_flag_variants", JsonObject(variantsMap))
            }
            JsonObject(sanitizedPayload + extra)
        } else {
            sanitizedPayload
        }

        val execution = Execution(
            id = executionId,
            workflowName = definition.name,
            workflowVersion = definition.version,
            idempotencyKey = idempotencyKey,
            correlationId = resolvedCorrelationId,
            currentState = definition.initialState,
            status = ExecutionStatus.RUNNING,
            contextData = effectivePayload,
            timeoutAt = null,
            traceId = traceId,
            tenantId = validatedTenant,
            createdAt = now,
            updatedAt = now
        )

        val initialEvent = ExecutionEvent(
            id = UuidV7.generate(),
            executionId = executionId,
            sequenceNum = 1,
            stateName = definition.initialState,
            eventType = EventType.WORKFLOW_STARTED,
            payload = effectivePayload,
            createdAt = now
        )

        val persisted = executionRepository.create(execution, initialEvent)
        if (persisted.id != execution.id) {
            return StartWorkflowResult(execution = persisted, isIdempotentReplay = true)
        }
        metrics.recordExecutionStarted(definition.name)
        val resultExecution = executionSemaphore.withPermit {
            sagaEngine.runFromCurrentState(persisted, definition)
        }
        return StartWorkflowResult(execution = resultExecution, isIdempotentReplay = false)
    }
}
