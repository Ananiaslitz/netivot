package com.sec.infrastructure.persistence

import com.sec.domain.model.FeatureFlag
import com.sec.domain.model.WorkflowRollout
import com.sec.domain.port.FeatureFlagPort
import com.sec.domain.port.WorkflowRolloutPort
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import java.sql.ResultSet
import javax.sql.DataSource

class PostgresFeatureFlagRepository(
    private val dataSource: DataSource,
    private val json: Json = Json { ignoreUnknownKeys = true }
) : FeatureFlagPort, WorkflowRolloutPort {

    override suspend fun resolveFlagsForTenant(tenantId: String): Map<String, JsonElement> =
        withContext(Dispatchers.IO) {
            dataSource.connection.use { conn ->
                conn.prepareStatement(
                    """
                    SELECT flag_key, tenant_id, enabled, value_json::text AS val_json
                    FROM feature_flags
                    WHERE tenant_id IN ('*', ?)
                    ORDER BY CASE WHEN tenant_id = '*' THEN 0 ELSE 1 END ASC
                    """.trimIndent()
                ).use { ps ->
                    ps.setString(1, tenantId)
                    ps.executeQuery().use { rs ->
                        val result = linkedMapOf<String, JsonElement>()
                        while (rs.next()) {
                            val key = rs.getString("flag_key")
                            val enabled = rs.getBoolean("enabled")
                            val rawVal = rs.getString("val_json") ?: "true"
                            val parsed = runCatching { json.parseToJsonElement(rawVal) }
                                .getOrElse { JsonPrimitive(true) }
                            result[key] = if (enabled) parsed else JsonPrimitive(false)
                        }
                        result
                    }
                }
            }
        }

    override suspend fun listFlags(): List<FeatureFlag> = withContext(Dispatchers.IO) {
        dataSource.connection.use { conn ->
            conn.prepareStatement(
                """
                SELECT flag_key, tenant_id, enabled, value_json::text AS val_json, description, updated_at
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
                INSERT INTO feature_flags (flag_key, tenant_id, enabled, value_json, description, updated_at)
                VALUES (?, ?, ?, ?::jsonb, ?, NOW())
                ON CONFLICT (flag_key, tenant_id) DO UPDATE SET
                    enabled = EXCLUDED.enabled,
                    value_json = EXCLUDED.value_json,
                    description = EXCLUDED.description,
                    updated_at = NOW()
                RETURNING flag_key, tenant_id, enabled, value_json::text AS val_json, description, updated_at
                """.trimIndent()
            ).use { ps ->
                ps.setString(1, flag.key)
                ps.setString(2, flag.tenantId)
                ps.setBoolean(3, flag.enabled)
                ps.setString(4, json.encodeToString(JsonElement.serializer(), flag.value))
                ps.setString(5, flag.description)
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
                    SELECT workflow_name, tenant_id, target_version, percentage, enabled, updated_at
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
                SELECT workflow_name, tenant_id, target_version, percentage, enabled, updated_at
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
                INSERT INTO workflow_rollouts (workflow_name, tenant_id, target_version, percentage, enabled, updated_at)
                VALUES (?, ?, ?, ?, ?, NOW())
                ON CONFLICT (workflow_name, tenant_id) DO UPDATE SET
                    target_version = EXCLUDED.target_version,
                    percentage = EXCLUDED.percentage,
                    enabled = EXCLUDED.enabled,
                    updated_at = NOW()
                RETURNING workflow_name, tenant_id, target_version, percentage, enabled, updated_at
                """.trimIndent()
            ).use { ps ->
                ps.setString(1, rollout.workflowName)
                ps.setString(2, rollout.tenantId)
                ps.setString(3, rollout.targetVersion)
                ps.setInt(4, rollout.percentage)
                ps.setBoolean(5, rollout.enabled)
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
        val parsed = runCatching { json.parseToJsonElement(rawVal) }.getOrElse { JsonPrimitive(true) }
        return FeatureFlag(
            key = getString("flag_key"),
            tenantId = getString("tenant_id"),
            enabled = getBoolean("enabled"),
            value = parsed,
            description = getString("description") ?: "",
            updatedAt = getTimestamp("updated_at").toInstant()
        )
    }

    private fun ResultSet.toRollout(): WorkflowRollout = WorkflowRollout(
        workflowName = getString("workflow_name"),
        tenantId = getString("tenant_id"),
        targetVersion = getString("target_version"),
        percentage = getInt("percentage"),
        enabled = getBoolean("enabled"),
        updatedAt = getTimestamp("updated_at").toInstant()
    )
}
