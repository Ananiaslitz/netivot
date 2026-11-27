package com.sec.infrastructure.persistence

import com.sec.domain.model.Tenant
import com.sec.domain.model.TenantStatus
import com.sec.domain.port.TenantRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import java.sql.ResultSet
import javax.sql.DataSource

class PostgresTenantRepository(
    private val dataSource: DataSource,
    private val json: Json = Json { ignoreUnknownKeys = true }
) : TenantRepository {

    override suspend fun findById(id: String): Tenant? = withContext(Dispatchers.IO) {
        dataSource.connection.use { conn ->
            conn.prepareStatement(
                """
                SELECT id, name, status, metadata::text AS metadata_json, created_at, updated_at
                FROM tenants
                WHERE id = ?
                """.trimIndent()
            ).use { ps ->
                ps.setString(1, id)
                ps.executeQuery().use { rs -> if (rs.next()) rs.toTenant() else null }
            }
        }
    }

    override suspend fun findAll(): List<Tenant> = withContext(Dispatchers.IO) {
        dataSource.connection.use { conn ->
            conn.prepareStatement(
                """
                SELECT id, name, status, metadata::text AS metadata_json, created_at, updated_at
                FROM tenants
                ORDER BY created_at ASC
                """.trimIndent()
            ).use { ps ->
                ps.executeQuery().use { rs ->
                    buildList {
                        while (rs.next()) add(rs.toTenant())
                    }
                }
            }
        }
    }

    override suspend fun create(tenant: Tenant): Tenant = withContext(Dispatchers.IO) {
        dataSource.connection.use { conn ->
            conn.prepareStatement(
                """
                INSERT INTO tenants (id, name, status, metadata, created_at, updated_at)
                VALUES (?, ?, ?, ?::jsonb, ?, ?)
                RETURNING id, name, status, metadata::text AS metadata_json, created_at, updated_at
                """.trimIndent()
            ).use { ps ->
                ps.setString(1, tenant.id)
                ps.setString(2, tenant.name)
                ps.setString(3, tenant.status.name)
                ps.setString(4, json.encodeToString(JsonObject.serializer(), tenant.metadata))
                ps.setTimestamp(5, java.sql.Timestamp.from(tenant.createdAt))
                ps.setTimestamp(6, java.sql.Timestamp.from(tenant.updatedAt))
                ps.executeQuery().use { rs ->
                    rs.next()
                    rs.toTenant()
                }
            }
        }
    }

    override suspend fun createIfAbsent(tenant: Tenant): Tenant = withContext(Dispatchers.IO) {
        dataSource.connection.use { conn ->
            conn.prepareStatement(
                """
                INSERT INTO tenants (id, name, status, metadata, created_at, updated_at)
                VALUES (?, ?, ?, ?::jsonb, ?, ?)
                ON CONFLICT (id) DO NOTHING
                """.trimIndent()
            ).use { ps ->
                ps.setString(1, tenant.id)
                ps.setString(2, tenant.name)
                ps.setString(3, tenant.status.name)
                ps.setString(4, json.encodeToString(JsonObject.serializer(), tenant.metadata))
                ps.setTimestamp(5, java.sql.Timestamp.from(tenant.createdAt))
                ps.setTimestamp(6, java.sql.Timestamp.from(tenant.updatedAt))
                ps.executeUpdate()
            }
            conn.prepareStatement(
                """
                SELECT id, name, status, metadata::text AS metadata_json, created_at, updated_at
                FROM tenants
                WHERE id = ?
                """.trimIndent()
            ).use { ps ->
                ps.setString(1, tenant.id)
                ps.executeQuery().use { rs ->
                    rs.next()
                    rs.toTenant()
                }
            }
        }
    }

    override suspend fun updateStatus(id: String, status: TenantStatus): Tenant? = withContext(Dispatchers.IO) {
        dataSource.connection.use { conn ->
            conn.prepareStatement(
                """
                UPDATE tenants
                SET status = ?, updated_at = NOW()
                WHERE id = ?
                RETURNING id, name, status, metadata::text AS metadata_json, created_at, updated_at
                """.trimIndent()
            ).use { ps ->
                ps.setString(1, status.name)
                ps.setString(2, id)
                ps.executeQuery().use { rs -> if (rs.next()) rs.toTenant() else null }
            }
        }
    }

    private fun ResultSet.toTenant(): Tenant {
        val rawMeta = getString("metadata_json") ?: "{}"
        val meta = runCatching { json.decodeFromString(JsonObject.serializer(), rawMeta) }
            .getOrElse { JsonObject(emptyMap()) }
        return Tenant(
            id = getString("id"),
            name = getString("name"),
            status = TenantStatus.valueOf(getString("status")),
            metadata = meta,
            createdAt = getTimestamp("created_at").toInstant(),
            updatedAt = getTimestamp("updated_at").toInstant()
        )
    }
}
