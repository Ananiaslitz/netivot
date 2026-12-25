package com.sec.application.usecase

import com.sec.domain.engine.ConditionEvaluator
import com.sec.domain.engine.FeatureFlagEvaluator
import com.sec.domain.model.FeatureFlag
import com.sec.domain.model.FlagEvaluationResult
import com.sec.domain.model.FlagRule
import com.sec.domain.model.FlagVariant
import com.sec.domain.model.WorkflowDefinition
import com.sec.domain.model.WorkflowNotFoundException
import com.sec.domain.model.WorkflowRollout
import com.sec.domain.port.DefinitionRepository
import com.sec.domain.port.FeatureFlagPort
import com.sec.domain.port.WorkflowRolloutPort
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.time.Instant

class FeatureFlagUseCase(
    private val featureFlagPort: FeatureFlagPort,
    private val workflowRolloutPort: WorkflowRolloutPort,
    private val definitionRepository: DefinitionRepository,
    private val conditionEvaluator: ConditionEvaluator = ConditionEvaluator()
) {
    private val flagEvaluator = FeatureFlagEvaluator(conditionEvaluator)

    suspend fun listFlags(): List<FeatureFlag> = featureFlagPort.listFlags()

    suspend fun upsertFlag(
        key: String,
        tenantId: String = "*",
        enabled: Boolean,
        value: JsonElement = JsonPrimitive(true),
        description: String = "",
        rolloutPercentage: Int = 100,
        salt: String = "",
        stickinessKey: String = "correlation_id",
        variants: List<FlagVariant> = emptyList(),
        rules: List<FlagRule> = emptyList()
    ): FeatureFlag {
        val cleanKey = key.trim()
        if (cleanKey.isEmpty() || cleanKey.length > 128) {
            throw IllegalArgumentException("Flag key must be between 1 and 128 characters")
        }
        rules.forEach { conditionEvaluator.validateSyntax(it.condition) }
        val cleanTenant = tenantId.trim().ifEmpty { "*" }
        return featureFlagPort.upsertFlag(
            FeatureFlag(
                key = cleanKey,
                tenantId = cleanTenant,
                enabled = enabled,
                value = value,
                description = description.trim(),
                rolloutPercentage = rolloutPercentage,
                salt = salt.trim(),
                stickinessKey = stickinessKey.trim().ifEmpty { "correlation_id" },
                variants = variants,
                rules = rules,
                updatedAt = Instant.now()
            )
        )
    }

    suspend fun deleteFlag(key: String, tenantId: String = "*"): Boolean =
        featureFlagPort.deleteFlag(key.trim(), tenantId.trim().ifEmpty { "*" })

    suspend fun evaluateFlag(
        key: String,
        tenantId: String = "default",
        correlationId: String,
        payload: JsonObject = JsonObject(emptyMap())
    ): FlagEvaluationResult {
        val flags = featureFlagPort.findEffectiveFlagsForTenant(tenantId)
        val flag = flags.firstOrNull { it.key == key.trim() }
            ?: return FlagEvaluationResult(key.trim(), JsonPrimitive(false), "NOT_FOUND")
        return flagEvaluator.evaluate(flag, tenantId, correlationId, payload)
    }

    suspend fun listRollouts(): List<WorkflowRollout> = workflowRolloutPort.listRollouts()

    suspend fun upsertRollout(
        workflowName: String,
        tenantId: String = "*",
        targetVersion: String,
        percentage: Int,
        enabled: Boolean = true,
        baselineVersion: String? = null
    ): WorkflowRollout {
        val cleanWf = workflowName.trim()
        val cleanVer = targetVersion.trim()
        val cleanBase = baselineVersion?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanWf.isEmpty() || cleanVer.isEmpty()) {
            throw IllegalArgumentException("workflowName and targetVersion must not be blank")
        }
        definitionRepository.findByNameAndVersion(cleanWf, cleanVer)
            ?: throw WorkflowNotFoundException("Workflow '$cleanWf' version '$cleanVer' is not registered")
        if (cleanBase != null) {
            definitionRepository.findByNameAndVersion(cleanWf, cleanBase)
                ?: throw WorkflowNotFoundException("Workflow '$cleanWf' baseline version '$cleanBase' is not registered")
        }

        return workflowRolloutPort.upsertRollout(
            WorkflowRollout(
                workflowName = cleanWf,
                tenantId = tenantId.trim().ifEmpty { "*" },
                targetVersion = cleanVer,
                baselineVersion = cleanBase,
                percentage = percentage,
                enabled = enabled,
                updatedAt = Instant.now()
            )
        )
    }

    suspend fun deleteRollout(workflowName: String, tenantId: String = "*"): Boolean =
        workflowRolloutPort.deleteRollout(workflowName.trim(), tenantId.trim().ifEmpty { "*" })

    suspend fun resolveFlagsDetailed(
        tenantId: String,
        correlationId: String = "",
        payload: JsonObject = JsonObject(emptyMap())
    ): Map<String, FlagEvaluationResult> {
        val flags = featureFlagPort.findEffectiveFlagsForTenant(tenantId)
        return flagEvaluator.evaluateAllDetailed(flags, tenantId, correlationId, payload)
    }

    suspend fun resolveFlagsObject(
        tenantId: String,
        correlationId: String = "",
        payload: JsonObject = JsonObject(emptyMap())
    ): JsonObject {
        val evaluated = resolveFlagsDetailed(tenantId, correlationId, payload).mapValues { it.value.value }
        return JsonObject(evaluated)
    }

    suspend fun resolveWorkflowDefinition(
        workflowName: String,
        tenantId: String,
        routingKey: String
    ): WorkflowDefinition {
        val rollout = workflowRolloutPort.findEffectiveRollout(workflowName, tenantId)
        if (rollout != null && rollout.enabled) {
            if (rollout.percentage > 0) {
                val bucket = deterministicBucket("$workflowName:$tenantId:$routingKey")
                if (bucket < rollout.percentage) {
                    definitionRepository.findByNameAndVersion(workflowName, rollout.targetVersion)?.let {
                        return it
                    }
                }
            }
            if (!rollout.baselineVersion.isNullOrBlank()) {
                definitionRepository.findByNameAndVersion(workflowName, rollout.baselineVersion)?.let {
                    return it
                }
            }
        }
        return definitionRepository.findLatest(workflowName)
            ?: throw WorkflowNotFoundException("Workflow '$workflowName' is not registered")
    }

    companion object {
        fun deterministicBucket(seed: String): Int {
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(seed.toByteArray(StandardCharsets.UTF_8))
            val value = ((digest[0].toInt() and 0xFF) shl 8) or (digest[1].toInt() and 0xFF)
            return value % 100
        }
    }
}
