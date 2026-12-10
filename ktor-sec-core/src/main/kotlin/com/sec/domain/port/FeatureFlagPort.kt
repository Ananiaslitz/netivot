package com.sec.domain.port

import com.sec.domain.model.FeatureFlag
import com.sec.domain.model.WorkflowRollout
import kotlinx.serialization.json.JsonElement

interface FeatureFlagPort {
    suspend fun resolveFlagsForTenant(tenantId: String): Map<String, JsonElement>
    suspend fun listFlags(): List<FeatureFlag>
    suspend fun upsertFlag(flag: FeatureFlag): FeatureFlag
    suspend fun deleteFlag(key: String, tenantId: String): Boolean
}

interface WorkflowRolloutPort {
    suspend fun findEffectiveRollout(workflowName: String, tenantId: String): WorkflowRollout?
    suspend fun listRollouts(): List<WorkflowRollout>
    suspend fun upsertRollout(rollout: WorkflowRollout): WorkflowRollout
    suspend fun deleteRollout(workflowName: String, tenantId: String): Boolean
}
