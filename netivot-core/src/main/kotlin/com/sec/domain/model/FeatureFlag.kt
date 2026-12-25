package com.sec.domain.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import java.time.Instant

@Serializable
data class FlagVariant(
    val name: String,
    val value: JsonElement,
    val weight: Int
) {
    init {
        require(name.isNotBlank()) { "Variant name must not be blank" }
        require(weight in 0..100) { "Variant weight must be between 0 and 100" }
    }
}

@Serializable
data class FlagRule(
    val condition: String,
    val value: JsonElement
) {
    init {
        require(condition.isNotBlank()) { "Rule condition must not be blank" }
    }
}

data class FeatureFlag(
    val key: String,
    val tenantId: String = "*",
    val enabled: Boolean,
    val value: JsonElement = JsonPrimitive(true),
    val description: String = "",
    val rolloutPercentage: Int = 100,
    val salt: String = "",
    val stickinessKey: String = "correlation_id",
    val variants: List<FlagVariant> = emptyList(),
    val rules: List<FlagRule> = emptyList(),
    val updatedAt: Instant = Instant.now()
) {
    init {
        require(rolloutPercentage in 0..100) { "rolloutPercentage must be between 0 and 100" }
        val totalWeight = variants.sumOf { it.weight }
        require(totalWeight <= 100) { "Sum of variant weights ($totalWeight) must not exceed 100" }
    }
}

data class FlagEvaluationResult(
    val key: String,
    val value: JsonElement,
    val reason: String,
    val bucket: Int? = null,
    val variant: String? = null
)

data class WorkflowRollout(
    val workflowName: String,
    val tenantId: String = "*",
    val targetVersion: String,
    val baselineVersion: String? = null,
    val percentage: Int,
    val enabled: Boolean = true,
    val updatedAt: Instant = Instant.now()
) {
    init {
        require(percentage in 0..100) { "Rollout percentage must be between 0 and 100" }
    }
}
