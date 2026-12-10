package com.sec.domain.model

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import java.time.Instant

data class FeatureFlag(
    val key: String,
    val tenantId: String = "*",
    val enabled: Boolean,
    val value: JsonElement = JsonPrimitive(true),
    val description: String = "",
    val updatedAt: Instant = Instant.now()
)

data class WorkflowRollout(
    val workflowName: String,
    val tenantId: String = "*",
    val targetVersion: String,
    val percentage: Int,
    val enabled: Boolean = true,
    val updatedAt: Instant = Instant.now()
) {
    init {
        require(percentage in 0..100) { "Rollout percentage must be between 0 and 100" }
    }
}
