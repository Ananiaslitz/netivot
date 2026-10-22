package com.sec.infrastructure.persistence

import com.sec.domain.model.UuidV7
import com.sec.domain.model.WorkflowDefinition
import com.sec.domain.model.UuidV7
import com.sec.domain.model.WorkflowDefinitionConflictException
import com.sec.domain.port.DefinitionRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.sql.DataSource

class PostgresDefinitionRepository(
    private val dataSource: DataSource
) : DefinitionRepository {

    private val byNameVersion = ConcurrentHashMap<String, WorkflowDefinition>()
    private val latestByName = ConcurrentHashMap<String, WorkflowDefinition>()

    override suspend fun upsertAndVerify(definition: WorkflowDefinition) {
        withContext(Dispatchers.IO) {
            dataSource.connection.use { conn ->
                val prevAutoCommit = conn.autoCommit
                conn.autoCommit = false
                try {
                    conn.prepareStatement(
                        """
                        INSERT INTO workflow_definitions (id, name, version, checksum_sha256, yaml_content)
                        VALUES (?, ?, ?, ?, ?)
                        ON CONFLICT (name, version) DO NOTHING
                        """.trimIndent()
                    ).use { ps ->
                        ps.setObject(1, UuidV7.generate())
                        ps.setString(2, definition.name)
                        ps.setString(3, definition.version)
                        ps.setString(4, definition.checksumSha256)
                        ps.setString(5, definition.rawYaml)
                        ps.executeUpdate()
                    }

                    val persistedChecksum = conn.prepareStatement(
                        "SELECT checksum_sha256 FROM workflow_definitions WHERE name = ? AND version = ?"
                    ).use { ps ->
                        ps.setString(1, definition.name)
                        ps.setString(2, definition.version)
                        ps.executeQuery().use { rs ->
                            if (rs.next()) rs.getString("checksum_sha256") else null
                        }
                    }

                    if (persistedChecksum != null && persistedChecksum != definition.checksumSha256) {
                        throw WorkflowDefinitionConflictException(
                            "Workflow '${definition.name}' version '${definition.version}' already registered " +
                                "with checksum '$persistedChecksum', cannot silently overwrite with '${definition.checksumSha256}'"
                        )
                    }

                    conn.commit()
                } catch (e: Exception) {
                    runCatching { conn.rollback() }
                    throw e
                } finally {
                    runCatching { conn.autoCommit = prevAutoCommit }
                }
            }
        }

        byNameVersion["${definition.name}:${definition.version}"] = definition
        latestByName[definition.name] = definition
    }

    override suspend fun findLatest(name: String): WorkflowDefinition? = latestByName[name]

    override suspend fun findByNameAndVersion(name: String, version: String): WorkflowDefinition? =
        byNameVersion["$name:$version"]

    override suspend fun findAllLatest(): List<WorkflowDefinition> =
        latestByName.values.sortedBy { it.name }
}
