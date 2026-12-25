package com.sec.infrastructure.persistence

import com.sec.domain.model.UuidV7
import com.sec.domain.port.SignalRepository
import com.sec.domain.port.WorkflowSignal
import com.sec.infrastructure.security.SensitiveDataProtector
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import java.util.UUID
import javax.sql.DataSource

class PostgresSignalRepository(
    private val dataSource: DataSource,
    private val json: Json = Json { ignoreUnknownKeys = true },
    private val dataProtector: SensitiveDataProtector = SensitiveDataProtector()
) : SignalRepository {

    override suspend fun sendSignal(
        tenantId: String,
        correlationId: String,
        signalName: String,
        payload: JsonObject
    ): WorkflowSignal = withContext(Dispatchers.IO) {
        val signal = WorkflowSignal(
            id = UuidV7.generate(),
            tenantId = tenantId,
            correlationId = correlationId,
            signalName = signalName,
            payload = payload
        )
        val protectedPayload = dataProtector.encryptForStorage(payload)
        dataSource.connection.use { conn ->
            conn.prepareStatement(
                """
                INSERT INTO workflow_signals (id, tenant_id, correlation_id, signal_name, payload, created_at)
                VALUES (?, ?, ?, ?, ?::jsonb, NOW())
                """.trimIndent()
            ).use { ps ->
                ps.setObject(1, signal.id)
                ps.setString(2, tenantId)
                ps.setString(3, correlationId)
                ps.setString(4, signalName)
                ps.setString(5, json.encodeToString(JsonObject.serializer(), protectedPayload))
                ps.executeUpdate()
            }
        }
        signal
    }

    override suspend fun consumeNextSignal(
        tenantId: String,
        correlationId: String,
        signalName: String
    ): WorkflowSignal? = withContext(Dispatchers.IO) {
        dataSource.connection.use { conn ->
            conn.prepareStatement(
                """
                UPDATE workflow_signals
                SET consumed_at = NOW()
                WHERE id = (
                    SELECT id FROM workflow_signals
                    WHERE tenant_id = ? AND correlation_id = ? AND signal_name = ? AND consumed_at IS NULL
                    ORDER BY created_at ASC
                    FOR UPDATE SKIP LOCKED
                    LIMIT 1
                )
                RETURNING id, tenant_id, correlation_id, signal_name, payload::text AS payload_json, consumed_at, created_at
                """.trimIndent()
            ).use { ps ->
                ps.setString(1, tenantId)
                ps.setString(2, correlationId)
                ps.setString(3, signalName)
                ps.executeQuery().use { rs ->
                    if (!rs.next()) null
                    else WorkflowSignal(
                        id = rs.getObject("id", UUID::class.java),
                        tenantId = rs.getString("tenant_id"),
                        correlationId = rs.getString("correlation_id"),
                        signalName = rs.getString("signal_name"),
                        payload = dataProtector.unprotectFromStorage(rs.getString("payload_json") ?: "{}"),
                        consumedAt = rs.getTimestamp("consumed_at")?.toInstant(),
                        createdAt = rs.getTimestamp("created_at").toInstant()
                    )
                }
            }
        }
    }

    override suspend fun listSignals(tenantId: String, correlationId: String): List<WorkflowSignal> =
        withContext(Dispatchers.IO) {
            dataSource.connection.use { conn ->
                conn.prepareStatement(
                    """
                    SELECT id, tenant_id, correlation_id, signal_name, payload::text AS payload_json, consumed_at, created_at
                    FROM workflow_signals
                    WHERE tenant_id = ? AND correlation_id = ?
                    ORDER BY created_at ASC
                    LIMIT 100
                    """.trimIndent()
                ).use { ps ->
                    ps.setString(1, tenantId)
                    ps.setString(2, correlationId)
                    ps.executeQuery().use { rs ->
                        buildList {
                            while (rs.next()) {
                                add(
                                    WorkflowSignal(
                                        id = rs.getObject("id", UUID::class.java),
                                        tenantId = rs.getString("tenant_id"),
                                        correlationId = rs.getString("correlation_id"),
                                        signalName = rs.getString("signal_name"),
                                        payload = dataProtector.unprotectFromStorage(rs.getString("payload_json") ?: "{}"),
                                        consumedAt = rs.getTimestamp("consumed_at")?.toInstant(),
                                        createdAt = rs.getTimestamp("created_at").toInstant()
                                    )
                                )
                            }
                        }
                    }
                }
            }
        }
}
