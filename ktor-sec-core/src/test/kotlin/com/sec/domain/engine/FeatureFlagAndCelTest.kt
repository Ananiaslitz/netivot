package com.sec.domain.engine

import com.sec.application.usecase.FeatureFlagUseCase
import com.sec.domain.model.FeatureFlag
import com.sec.domain.model.StateNode
import com.sec.domain.model.StateType
import com.sec.domain.model.WorkflowDefinition
import com.sec.domain.model.WorkflowRollout
import com.sec.domain.port.DefinitionRepository
import com.sec.domain.port.FeatureFlagPort
import com.sec.domain.port.WorkflowRolloutPort
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class FeatureFlagAndCelTest {

    @Test
    fun `ConditionEvaluator evaluates dynamic flags alongside payload`() {
        val evaluator = ConditionEvaluator()
        evaluator.validateSyntax("flags.enable_vip == true && payload.amount > 100")

        val ctxEnabled = buildJsonObject {
            put("amount", 250)
            put("_flags", buildJsonObject { put("enable_vip", true) })
        }
        assertTrue(evaluator.evaluate("flags.enable_vip == true && payload.amount > 100", ctxEnabled))

        val ctxDisabled = buildJsonObject {
            put("amount", 250)
            put("_flags", buildJsonObject { put("enable_vip", false) })
        }
        assertFalse(evaluator.evaluate("flags.enable_vip == true && payload.amount > 100", ctxDisabled))
    }

    @Test
    fun `FeatureFlagUseCase routes canary deterministically and respects tenant override`() = runBlocking {
        val defV1 = WorkflowDefinition("wf", "1.0.0", "START", mapOf("START" to StateNode("START", StateType.END)), "hash1", "")
        val defV2 = WorkflowDefinition("wf", "2.0.0", "START", mapOf("START" to StateNode("START", StateType.END)), "hash2", "")
        val defRepo = object : DefinitionRepository {
            override suspend fun upsertAndVerify(definition: WorkflowDefinition) {}
            override suspend fun findLatest(name: String) = defV1
            override suspend fun findByNameAndVersion(name: String, version: String) =
                if (version == "2.0.0") defV2 else defV1
            override suspend fun findAllLatest() = listOf(defV1)
        }
        val flagPort = object : FeatureFlagPort {
            override suspend fun resolveFlagsForTenant(tenantId: String) = mapOf<String, JsonElement>()
            override suspend fun listFlags() = emptyList<FeatureFlag>()
            override suspend fun upsertFlag(flag: FeatureFlag) = flag
            override suspend fun deleteFlag(key: String, tenantId: String) = true
        }
        val rolloutPort = object : WorkflowRolloutPort {
            override suspend fun findEffectiveRollout(workflowName: String, tenantId: String): WorkflowRollout? =
                if (tenantId == "beta-coop") WorkflowRollout("wf", "beta-coop", "2.0.0", 100, true)
                else WorkflowRollout("wf", "*", "2.0.0", 0, true)
            override suspend fun listRollouts() = emptyList<WorkflowRollout>()
            override suspend fun upsertRollout(rollout: WorkflowRollout) = rollout
            override suspend fun deleteRollout(workflowName: String, tenantId: String) = true
        }

        val useCase = FeatureFlagUseCase(flagPort, rolloutPort, defRepo)
        assertEquals("2.0.0", useCase.resolveWorkflowDefinition("wf", "beta-coop", "corr-1").version)
        assertEquals("1.0.0", useCase.resolveWorkflowDefinition("wf", "default", "corr-1").version)

        val b1 = FeatureFlagUseCase.deterministicBucket("wf:default:corr-123")
        val b2 = FeatureFlagUseCase.deterministicBucket("wf:default:corr-123")
        assertEquals(b1, b2)
        assertTrue(b1 in 0..99)
    }
}
