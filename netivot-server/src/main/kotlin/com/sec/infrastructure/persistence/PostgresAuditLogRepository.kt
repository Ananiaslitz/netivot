package com.sec.infrastructure.persistence

import com.sec.domain.port.AuditEntry
import com.sec.domain.port.AuditLogRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import java.sql.Timestamp
import java.util.UUID
import javax.sql.DataSource

class PostgresAuditLogRepository(
    private val dataSource: DataSource,
    private val json: Json = Json { ignoreUnknownKeys = true }
) : AuditLogRepository {

    override suspend fun record(entry: AuditEntry) {
        withContext(Dispatchers.IO) {
            dataSource.connection.use { conn ->
                conn.prepareStatement(
                    """
                    INSERT INTO admin_audit_log (id, tenant_id, actor, action, resource_type, resource_id, details, created_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?::jsonb, ?)
                    """.trimIndent()
                ).use { ps ->
                    ps.setObject(1, entry.id)
                    ps.setString(2, entry.tenantId)
                    ps.setString(3, entry.actor)
                    ps.setString(4, entry.action)
                    ps.setString(5, entry.resourceType)
                    ps.setString(6, entry.resourceId)
                    ps.setString(7, json.encodeToString(JsonObject.serializer(), entry.details))
                    ps.setTimestamp(8, Timestamp.from(entry.createdAt))
                    ps.executeUpdate()
                }
            }
        }
    }

    override suspend fun list(tenantId: String?, limit: Int): List<AuditEntry> = withContext(Dispatchers.IO) {
        dataSource.connection.use { conn ->
            val sql = buildString {
                append("SELECT id, tenant_id, actor, action, resource_type, resource_id, details::text AS details_json, created_at FROM admin_audit_log ")
                if (tenantId != null) append("WHERE tenant_id = ? ")
                append("ORDER BY created_at DESC LIMIT ?")
            }
            conn.prepareStatement(sql).use { ps ->
                var idx = 1
                if (tenantId != null) ps.setString(idx++, tenantId)
                ps.setInt(idx, limit.coerceIn(1, 500))
                ps.executeQuery().use { rs ->
                    buildList {
                        while (rs.next()) {
                            val detailsRaw = rs.getString("details_json") ?: "{}"
                            val detailsObj = runCatching {
                                json.decodeFromString(JsonObject.serializer(), detailsRaw)
                            }.getOrElse { JsonObject(emptyMap()) }
                            add(
                                AuditEntry(
                                    id = rs.getObject("id", UUID::class.java),
                                    tenantId = rs.getString("tenant_id"),
                                    actor = rs.getString("actor"),
                                    action = rs.getString("action"),
                                    resourceType = rs.getString("resource_type"),
                                    resourceId = rs.getString("resource_id"),
                                    details = detailsObj,
                                    createdAt = rs.getTimestamp("created_at").toInstant()
                                )
                            )
                        }
                    }
                }
            }
        }
    }

    override suspend fun ensureNextMonthlyPartition() {
        withContext(Dispatchers.IO) {
            dataSource.connection.use { conn ->
                conn.createStatement().use { stmt ->
                    stmt.execute("SELECT ensure_monthly_audit_partition(NOW())")
                    stmt.execute("SELECT ensure_monthly_audit_partition(NOW() + INTERVAL '1 month')")
                }
            }
        }
    }
}
