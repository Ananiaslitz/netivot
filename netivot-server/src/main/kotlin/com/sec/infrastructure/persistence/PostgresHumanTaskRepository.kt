package com.sec.infrastructure.persistence

import com.sec.domain.port.HumanTask
import com.sec.domain.port.HumanTaskRepository
import com.sec.domain.port.HumanTaskStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import java.sql.Timestamp
import java.util.UUID
import javax.sql.DataSource

class PostgresHumanTaskRepository(
    private val dataSource: DataSource,
    private val json: Json = Json { ignoreUnknownKeys = true }
) : HumanTaskRepository {

    override suspend fun create(task: HumanTask): HumanTask = withContext(Dispatchers.IO) {
        dataSource.connection.use { conn ->
            conn.prepareStatement(
                """
                INSERT INTO workflow_human_tasks (
                    id, tenant_id, execution_id, state_name, title, assignee, candidate_groups,
                    form_schema, form_data, status, sla_expires_at, created_at, updated_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?::jsonb, ?::jsonb, ?::jsonb, ?, ?, NOW(), NOW())
                """.trimIndent()
            ).use { ps ->
                ps.setObject(1, task.id)
                ps.setString(2, task.tenantId)
                ps.setObject(3, task.executionId)
                ps.setString(4, task.stateName)
                ps.setString(5, task.title)
                ps.setString(6, task.assignee)
                ps.setString(7, json.encodeToString(ListSerializer(String.serializer()), task.candidateGroups))
                ps.setString(8, json.encodeToString(JsonObject.serializer(), task.formSchema))
                ps.setString(9, json.encodeToString(JsonObject.serializer(), task.formData))
                ps.setString(10, task.status.name)
                ps.setTimestamp(11, task.slaExpiresAt?.let { Timestamp.from(it) })
                ps.executeUpdate()
            }
        }
        task
    }

    override suspend fun findById(id: UUID): HumanTask? = withContext(Dispatchers.IO) {
        dataSource.connection.use { conn ->
            conn.prepareStatement(
                """
                SELECT id, tenant_id, execution_id, state_name, title, assignee,
                       candidate_groups::text AS groups_json, form_schema::text AS schema_json,
                       form_data::text AS data_json, status, claimed_by, completed_by,
                       sla_expires_at, created_at, updated_at
                FROM workflow_human_tasks
                WHERE id = ?
                """.trimIndent()
            ).use { ps ->
                ps.setObject(1, id)
                ps.executeQuery().use { rs -> if (rs.next()) mapRow(rs) else null }
            }
        }
    }

    override suspend fun listInbox(
        tenantId: String,
        status: HumanTaskStatus?,
        assignee: String?,
        limit: Int
    ): List<HumanTask> = withContext(Dispatchers.IO) {
        val conditions = mutableListOf("tenant_id = ?")
        if (status != null) {
            conditions.add("status = ?")
        } else {
            conditions.add("status IN ('PENDING', 'CLAIMED')")
        }
        if (!assignee.isNullOrBlank()) {
            conditions.add("(assignee = ? OR claimed_by = ?)")
        }
        val whereClause = conditions.joinToString(" AND ")
        dataSource.connection.use { conn ->
            conn.prepareStatement(
                """
                SELECT id, tenant_id, execution_id, state_name, title, assignee,
                       candidate_groups::text AS groups_json, form_schema::text AS schema_json,
                       form_data::text AS data_json, status, claimed_by, completed_by,
                       sla_expires_at, created_at, updated_at
                FROM workflow_human_tasks
                WHERE $whereClause
                ORDER BY sla_expires_at ASC NULLS LAST, created_at ASC
                LIMIT ?
                """.trimIndent()
            ).use { ps ->
                var idx = 1
                ps.setString(idx++, tenantId)
                if (status != null) ps.setString(idx++, status.name)
                if (!assignee.isNullOrBlank()) {
                    ps.setString(idx++, assignee)
                    ps.setString(idx++, assignee)
                }
                ps.setInt(idx, limit.coerceIn(1, 200))
                ps.executeQuery().use { rs ->
                    buildList { while (rs.next()) add(mapRow(rs)) }
                }
            }
        }
    }

    override suspend fun claim(taskId: UUID, actor: String, tenantId: String?): HumanTask? = withContext(Dispatchers.IO) {
        dataSource.connection.use { conn ->
            val tenantFilter = if (tenantId != null) " AND tenant_id = ?" else ""
            conn.prepareStatement(
                """
                UPDATE workflow_human_tasks
                SET status = 'CLAIMED', claimed_by = ?, updated_at = NOW()
                WHERE id = ?$tenantFilter AND (status = 'PENDING' OR (status = 'CLAIMED' AND claimed_by = ?))
                RETURNING id, tenant_id, execution_id, state_name, title, assignee,
                          candidate_groups::text AS groups_json, form_schema::text AS schema_json,
                          form_data::text AS data_json, status, claimed_by, completed_by,
                          sla_expires_at, created_at, updated_at
                """.trimIndent()
            ).use { ps ->
                var idx = 1
                ps.setString(idx++, actor)
                ps.setObject(idx++, taskId)
                if (tenantId != null) ps.setString(idx++, tenantId)
                ps.setString(idx, actor)
                ps.executeQuery().use { rs -> if (rs.next()) mapRow(rs) else null }
            }
        }
    }

    override suspend fun complete(
        taskId: UUID,
        actor: String,
        approved: Boolean,
        formData: JsonObject,
        tenantId: String?
    ): HumanTask? = withContext(Dispatchers.IO) {
        val nextStatus = if (approved) HumanTaskStatus.COMPLETED else HumanTaskStatus.REJECTED
        dataSource.connection.use { conn ->
            val tenantFilter = if (tenantId != null) " AND tenant_id = ?" else ""
            conn.prepareStatement(
                """
                UPDATE workflow_human_tasks
                SET status = ?, completed_by = ?, form_data = ?::jsonb, updated_at = NOW()
                WHERE id = ?$tenantFilter AND (status = 'PENDING' OR (status = 'CLAIMED' AND (claimed_by IS NULL OR claimed_by = ?)))
                RETURNING id, tenant_id, execution_id, state_name, title, assignee,
                          candidate_groups::text AS groups_json, form_schema::text AS schema_json,
                          form_data::text AS data_json, status, claimed_by, completed_by,
                          sla_expires_at, created_at, updated_at
                """.trimIndent()
            ).use { ps ->
                var idx = 1
                ps.setString(idx++, nextStatus.name)
                ps.setString(idx++, actor)
                ps.setString(idx++, json.encodeToString(JsonObject.serializer(), formData))
                ps.setObject(idx++, taskId)
                if (tenantId != null) ps.setString(idx++, tenantId)
                ps.setString(idx, actor)
                ps.executeQuery().use { rs -> if (rs.next()) mapRow(rs) else null }
            }
        }
    }

    private fun mapRow(rs: java.sql.ResultSet): HumanTask {
        val groups = runCatching {
            json.decodeFromString(ListSerializer(String.serializer()), rs.getString("groups_json") ?: "[]")
        }.getOrDefault(emptyList())
        val schema = runCatching {
            json.decodeFromString(JsonObject.serializer(), rs.getString("schema_json") ?: "{}")
        }.getOrDefault(JsonObject(emptyMap()))
        val data = runCatching {
            json.decodeFromString(JsonObject.serializer(), rs.getString("data_json") ?: "{}")
        }.getOrDefault(JsonObject(emptyMap()))
        return HumanTask(
            id = rs.getObject("id", UUID::class.java),
            tenantId = rs.getString("tenant_id"),
            executionId = rs.getObject("execution_id", UUID::class.java),
            stateName = rs.getString("state_name"),
            title = rs.getString("title"),
            assignee = rs.getString("assignee"),
            candidateGroups = groups,
            formSchema = schema,
            formData = data,
            status = HumanTaskStatus.valueOf(rs.getString("status")),
            claimedBy = rs.getString("claimed_by"),
            completedBy = rs.getString("completed_by"),
            slaExpiresAt = rs.getTimestamp("sla_expires_at")?.toInstant(),
            createdAt = rs.getTimestamp("created_at").toInstant(),
            updatedAt = rs.getTimestamp("updated_at").toInstant()
        )
    }
}
