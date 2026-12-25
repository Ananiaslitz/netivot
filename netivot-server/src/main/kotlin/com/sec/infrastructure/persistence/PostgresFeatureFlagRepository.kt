package com.sec.infrastructure.persistence

import com.sec.domain.model.FeatureFlag
import com.sec.domain.model.FlagRule
import com.sec.domain.model.FlagVariant
import com.sec.domain.model.WorkflowRollout
import com.sec.domain.port.FeatureFlagPort
import com.sec.domain.port.WorkflowRolloutPort
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import java.sql.ResultSet
import javax.sql.DataSource

class PostgresFeatureFlagRepository(
    private val dataSource: DataSource,
    private val json: Json = Json { ignoreUnknownKeys = true }
) : FeatureFlagPort, WorkflowRolloutPort {

    private val variantsSerializer = ListSerializer(FlagVariant.serializer())
    private val rulesSerializer = ListSerializer(FlagRule.serializer())

    override suspend fun findEffectiveFlagsForTenant(tenantId: String): List<FeatureFlag> =
        withContext(Dispatchers.IO) {
            dataSource.connection.use { conn ->
                conn.prepareStatement(
                    """
                    SELECT flag_key, tenant_id, enabled, value_json::text AS val_json, description,
                           rollout_percentage, salt, stickiness_key,
                           variants_json::text AS variants_raw, rules_json::text AS rules_raw, updated_at
                    FROM feature_flags
                    WHERE tenant_id IN ('*', ?)
                    ORDER BY CASE WHEN tenant_id = '*' THEN 0 ELSE 1 END ASC
                    """.trimIndent()
                ).use { ps ->
                    ps.setString(1, tenantId)
                    ps.executeQuery().use { rs ->
                        val byKey = linkedMapOf<String, FeatureFlag>()
                        while (rs.next()) {
                            val flag = rs.toFeatureFlag()
                            byKey[flag.key] = flag
                        }
                        byKey.values.toList()
                    }
                }
            }
        }

    override suspend fun listFlags(): List<FeatureFlag> = withContext(Dispatchers.IO) {
        dataSource.connection.use { conn ->
            conn.prepareStatement(
                """
                SELECT flag_key, tenant_id, enabled, value_json::text AS val_json, description,
                       rollout_percentage, salt, stickiness_key,
                       variants_json::text AS variants_raw, rules_json::text AS rules_raw, updated_at
                FROM feature_flags
                ORDER BY flag_key ASC, tenant_id ASC
                """.trimIndent()
            ).use { ps ->
                ps.executeQuery().use { rs ->
                    buildList { while (rs.next()) add(rs.toFeatureFlag()) }
                }
            }
        }
    }

    override suspend fun upsertFlag(flag: FeatureFlag): FeatureFlag = withContext(Dispatchers.IO) {
        dataSource.connection.use { conn ->
            conn.prepareStatement(
                """
                INSERT INTO feature_flags (
                    flag_key, tenant_id, enabled, value_json, description,
                    rollout_percentage, salt, stickiness_key, variants_json, rules_json, updated_at
                )
                VALUES (?, ?, ?, ?::jsonb, ?, ?, ?, ?, ?::jsonb, ?::jsonb, NOW())
                ON CONFLICT (flag_key, tenant_id) DO UPDATE SET
                    enabled = EXCLUDED.enabled,
                    value_json = EXCLUDED.value_json,
                    description = EXCLUDED.description,
                    rollout_percentage = EXCLUDED.rollout_percentage,
                    salt = EXCLUDED.salt,
                    stickiness_key = EXCLUDED.stickiness_key,
                    variants_json = EXCLUDED.variants_json,
                    rules_json = EXCLUDED.rules_json,
                    updated_at = NOW()
                RETURNING flag_key, tenant_id, enabled, value_json::text AS val_json, description,
                          rollout_percentage, salt, stickiness_key,
                          variants_json::text AS variants_raw, rules_json::text AS rules_raw, updated_at
                """.trimIndent()
            ).use { ps ->
                ps.setString(1, flag.key)
                ps.setString(2, flag.tenantId)
                ps.setBoolean(3, flag.enabled)
                ps.setString(4, json.encodeToString(JsonElement.serializer(), flag.value))
                ps.setString(5, flag.description)
                ps.setInt(6, flag.rolloutPercentage)
                ps.setString(7, flag.salt)
                ps.setString(8, flag.stickinessKey)
                ps.setString(9, json.encodeToString(variantsSerializer, flag.variants))
                ps.setString(10, json.encodeToString(rulesSerializer, flag.rules))
                ps.executeQuery().use { rs ->
                    rs.next()
                    rs.toFeatureFlag()
                }
            }
        }
    }

    override suspend fun deleteFlag(key: String, tenantId: String): Boolean = withContext(Dispatchers.IO) {
        dataSource.connection.use { conn ->
            conn.prepareStatement("DELETE FROM feature_flags WHERE flag_key = ? AND tenant_id = ?").use { ps ->
                ps.setString(1, key)
                ps.setString(2, tenantId)
                ps.executeUpdate() > 0
            }
        }
    }

    override suspend fun findEffectiveRollout(workflowName: String, tenantId: String): WorkflowRollout? =
        withContext(Dispatchers.IO) {
            dataSource.connection.use { conn ->
                conn.prepareStatement(
                    """
                    SELECT workflow_name, tenant_id, target_version, baseline_version, percentage, enabled, updated_at
                    FROM workflow_rollouts
                    WHERE workflow_name = ? AND tenant_id IN (?, '*')
                    ORDER BY CASE WHEN tenant_id = '*' THEN 1 ELSE 0 END ASC
                    LIMIT 1
                    """.trimIndent()
                ).use { ps ->
                    ps.setString(1, workflowName)
                    ps.setString(2, tenantId)
                    ps.executeQuery().use { rs -> if (rs.next()) rs.toRollout() else null }
                }
            }
        }

    override suspend fun listRollouts(): List<WorkflowRollout> = withContext(Dispatchers.IO) {
        dataSource.connection.use { conn ->
            conn.prepareStatement(
                """
                SELECT workflow_name, tenant_id, target_version, baseline_version, percentage, enabled, updated_at
                FROM workflow_rollouts
                ORDER BY workflow_name ASC, tenant_id ASC
                """.trimIndent()
            ).use { ps ->
                ps.executeQuery().use { rs ->
                    buildList { while (rs.next()) add(rs.toRollout()) }
                }
            }
        }
    }

    override suspend fun upsertRollout(rollout: WorkflowRollout): WorkflowRollout = withContext(Dispatchers.IO) {
        dataSource.connection.use { conn ->
            conn.prepareStatement(
                """
                INSERT INTO workflow_rollouts (workflow_name, tenant_id, target_version, baseline_version, percentage, enabled, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, NOW())
                ON CONFLICT (workflow_name, tenant_id) DO UPDATE SET
                    target_version = EXCLUDED.target_version,
                    baseline_version = EXCLUDED.baseline_version,
                    percentage = EXCLUDED.percentage,
                    enabled = EXCLUDED.enabled,
                    updated_at = NOW()
                RETURNING workflow_name, tenant_id, target_version, baseline_version, percentage, enabled, updated_at
                """.trimIndent()
            ).use { ps ->
                ps.setString(1, rollout.workflowName)
                ps.setString(2, rollout.tenantId)
                ps.setString(3, rollout.targetVersion)
                ps.setString(4, rollout.baselineVersion)
                ps.setInt(5, rollout.percentage)
                ps.setBoolean(6, rollout.enabled)
                ps.executeQuery().use { rs ->
                    rs.next()
                    rs.toRollout()
                }
            }
        }
    }

    override suspend fun deleteRollout(workflowName: String, tenantId: String): Boolean =
        withContext(Dispatchers.IO) {
            dataSource.connection.use { conn ->
                conn.prepareStatement("DELETE FROM workflow_rollouts WHERE workflow_name = ? AND tenant_id = ?").use { ps ->
                    ps.setString(1, workflowName)
                    ps.setString(2, tenantId)
                    ps.executeUpdate() > 0
                }
            }
        }

    private fun ResultSet.toFeatureFlag(): FeatureFlag {
        val rawVal = getString("val_json") ?: "true"
        val parsedVal = runCatching { json.parseToJsonElement(rawVal) }.getOrElse { JsonPrimitive(true) }
        val rawVariants = getString("variants_raw") ?: "[]"
        val parsedVariants = runCatching { json.decodeFromString(variantsSerializer, rawVariants) }.getOrElse { emptyList() }
        val rawRules = getString("rules_raw") ?: "[]"
        val parsedRules = runCatching { json.decodeFromString(rulesSerializer, rawRules) }.getOrElse { emptyList() }
        return FeatureFlag(
            key = getString("flag_key"),
            tenantId = getString("tenant_id"),
            enabled = getBoolean("enabled"),
            value = parsedVal,
            description = getString("description") ?: "",
            rolloutPercentage = getInt("rollout_percentage"),
            salt = getString("salt") ?: "",
            stickinessKey = getString("stickiness_key") ?: "correlation_id",
            variants = parsedVariants,
            rules = parsedRules,
            updatedAt = getTimestamp("updated_at").toInstant()
        )
    }

    private fun ResultSet.toRollout(): WorkflowRollout = WorkflowRollout(
        workflowName = getString("workflow_name"),
        tenantId = getString("tenant_id"),
        targetVersion = getString("target_version"),
        baselineVersion = getString("baseline_version"),
        percentage = getInt("percentage"),
        enabled = getBoolean("enabled"),
        updatedAt = getTimestamp("updated_at").toInstant()
    )
}
