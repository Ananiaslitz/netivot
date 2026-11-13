package com.sec.infrastructure.persistence

import com.sec.domain.model.UuidV7
import com.sec.domain.model.WorkflowDefinition
import com.sec.domain.model.WorkflowDefinitionConflictException
import com.sec.domain.port.DefinitionRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory
import java.util.concurrent.ConcurrentHashMap
import javax.sql.DataSource

class PostgresDefinitionRepository(
    private val dataSource: DataSource
) : DefinitionRepository {

    private val logger = LoggerFactory.getLogger(PostgresDefinitionRepository::class.java)
    private val byNameVersion = ConcurrentHashMap<String, WorkflowDefinition>()
    private val latestByName = ConcurrentHashMap<String, WorkflowDefinition>()

    override suspend fun loadPersistedVersions(parser: (String) -> WorkflowDefinition) {
        val rawYamls = withContext(Dispatchers.IO) {
            dataSource.connection.use { conn ->
                conn.prepareStatement(
                    "SELECT yaml_content FROM workflow_definitions ORDER BY created_at ASC"
                ).use { ps ->
                    ps.executeQuery().use { rs ->
                        buildList {
                            while (rs.next()) add(rs.getString("yaml_content"))
                        }
                    }
                }
            }
        }

        for (raw in rawYamls) {
            runCatching {
                val def = parser(raw)
                registerInMemory(def)
            }.onFailure { err ->
                logger.warn("Skipping persisted workflow version that failed parse: {}", err.message)
            }
        }
    }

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

        registerInMemory(definition)
    }

    override suspend fun findLatest(name: String): WorkflowDefinition? = latestByName[name]

    override suspend fun findByNameAndVersion(name: String, version: String): WorkflowDefinition? =
        byNameVersion["$name:$version"]

    override suspend fun findAllLatest(): List<WorkflowDefinition> =
        latestByName.values.sortedBy { it.name }

    private fun registerInMemory(definition: WorkflowDefinition) {
        byNameVersion["${definition.name}:${definition.version}"] = definition
        latestByName.compute(definition.name) { _, current ->
            if (current == null || compareSemVer(definition.version, current.version) >= 0) {
                definition
            } else {
                current
            }
        }
    }

    internal fun compareSemVer(a: String, b: String): Int {
        val partsA = a.removePrefix("v").split(".", "-").map { it.toIntOrNull() ?: 0 }
        val partsB = b.removePrefix("v").split(".", "-").map { it.toIntOrNull() ?: 0 }
        val maxLen = maxOf(partsA.size, partsB.size)
        for (i in 0 until maxLen) {
            val va = partsA.getOrElse(i) { 0 }
            val vb = partsB.getOrElse(i) { 0 }
            if (va != vb) return va.compareTo(vb)
        }
        return a.compareTo(b)
    }
}
