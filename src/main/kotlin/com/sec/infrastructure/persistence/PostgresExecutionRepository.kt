package com.sec.infrastructure.persistence

import com.sec.domain.model.EventType
import com.sec.domain.model.Execution
import com.sec.domain.model.ExecutionEvent
import com.sec.domain.model.ExecutionStatus
import com.sec.domain.model.OptimisticLockException
import com.sec.domain.model.UuidV7
import com.sec.domain.port.ExecutionRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.postgresql.util.PGobject
import java.sql.Connection
import java.sql.ResultSet
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID
import javax.sql.DataSource

class PostgresExecutionRepository(
    private val dataSource: DataSource,
    private val json: Json = Json { ignoreUnknownKeys = true }
) : ExecutionRepository {

    override suspend fun create(execution: Execution, initialEvent: ExecutionEvent): Execution {
        return withContext(Dispatchers.IO) {
            inTransaction { conn ->
                val inserted = conn.prepareStatement(
                    """
                    INSERT INTO workflow_executions (
                        id, workflow_name, workflow_version, idempotency_key, correlation_id,
                        current_state, status, context_data, timeout_at, trace_id, version, created_at, updated_at
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    ON CONFLICT (idempotency_key) DO NOTHING
                    """.trimIndent()
                ).use { ps ->
                    ps.setObject(1, execution.id)
                    ps.setString(2, execution.workflowName)
                    ps.setString(3, execution.workflowVersion)
                    ps.setString(4, execution.idempotencyKey)
                    ps.setString(5, execution.correlationId)
                    ps.setString(6, execution.currentState)
                    ps.setString(7, execution.status.name)
                    ps.setObject(8, toJsonb(execution.contextData))
                    ps.setTimestamp(9, execution.timeoutAt?.let { Timestamp.from(it) })
                    ps.setString(10, execution.traceId)
                    ps.setLong(11, execution.version)
                    ps.setTimestamp(12, Timestamp.from(execution.createdAt))
                    ps.setTimestamp(13, Timestamp.from(execution.updatedAt))
                    ps.executeUpdate()
                }

                if (inserted == 0) {
                    return@inTransaction selectByIdempotencyKey(conn, execution.idempotencyKey)
                        ?: error("Execution conflict on idempotency_key='${execution.idempotencyKey}' but row not found")
                }

                insertEvent(conn, initialEvent)
                execution
            }
        }
    }

    override suspend fun findById(id: UUID): Execution? {
        return withContext(Dispatchers.IO) {
            dataSource.connection.use { conn ->
                conn.prepareStatement(
                    """
                    SELECT id, workflow_name, workflow_version, idempotency_key, correlation_id,
                           current_state, status, context_data::text AS context_json, timeout_at, trace_id,
                           version, created_at, updated_at
                    FROM workflow_executions
                    WHERE id = ?
                    """.trimIndent()
                ).use { ps ->
                    ps.setObject(1, id)
                    ps.executeQuery().use { rs ->
                        if (rs.next()) rs.toExecution() else null
                    }
                }
            }
        }
    }

    override suspend fun findByIdempotencyKey(idempotencyKey: String): Execution? {
        return withContext(Dispatchers.IO) {
            dataSource.connection.use { conn ->
                selectByIdempotencyKey(conn, idempotencyKey)
            }
        }
    }

    override suspend fun findByCorrelationId(correlationId: String): Execution? {
        return withContext(Dispatchers.IO) {
            dataSource.connection.use { conn ->
                conn.prepareStatement(
                    """
                    SELECT id, workflow_name, workflow_version, idempotency_key, correlation_id,
                           current_state, status, context_data::text AS context_json, timeout_at, trace_id,
                           version, created_at, updated_at
                    FROM workflow_executions
                    WHERE correlation_id = ?
                    """.trimIndent()
                ).use { ps ->
                    ps.setString(1, correlationId)
                    ps.executeQuery().use { rs ->
                        if (rs.next()) rs.toExecution() else null
                    }
                }
            }
        }
    }

    override suspend fun findEvents(executionId: UUID): List<ExecutionEvent> {
        return withContext(Dispatchers.IO) {
            dataSource.connection.use { conn ->
                conn.prepareStatement(
                    """
                    SELECT id, execution_id, sequence_num, state_name, event_type,
                           payload::text AS payload_json, created_at
                    FROM workflow_events
                    WHERE execution_id = ?
                    ORDER BY sequence_num ASC
                    """.trimIndent()
                ).use { ps ->
                    ps.setObject(1, executionId)
                    ps.executeQuery().use { rs ->
                        buildList {
                            while (rs.next()) add(rs.toExecutionEvent())
                        }
                    }
                }
            }
        }
    }

    override suspend fun findCompletedStepsDescending(executionId: UUID): List<ExecutionEvent> {
        return withContext(Dispatchers.IO) {
            dataSource.connection.use { conn ->
                conn.prepareStatement(
                    """
                    SELECT id, execution_id, sequence_num, state_name, event_type,
                           payload::text AS payload_json, created_at
                    FROM workflow_events
                    WHERE execution_id = ? AND event_type = ?
                    ORDER BY sequence_num DESC
                    """.trimIndent()
                ).use { ps ->
                    ps.setObject(1, executionId)
                    ps.setString(2, EventType.STEP_OK.name)
                    ps.executeQuery().use { rs ->
                        buildList {
                            while (rs.next()) add(rs.toExecutionEvent())
                        }
                    }
                }
            }
        }
    }

    override suspend fun updateAndAppendEvent(
        execution: Execution,
        stateName: String,
        eventType: EventType,
        payload: JsonObject
    ): Execution {
        return withContext(Dispatchers.IO) {
            inTransaction { conn ->
                val now = Instant.now()
                val inserted = conn.prepareStatement(
                    """
                    WITH updated AS (
                        UPDATE workflow_executions
                        SET current_state = ?,
                            status = ?,
                            context_data = ?,
                            timeout_at = ?,
                            version = version + 1,
                            updated_at = ?
                        WHERE id = ? AND version = ?
                        RETURNING id
                    ),
                    next_seq AS (
                        SELECT COALESCE(MAX(sequence_num), 0) + 1 AS seq
                        FROM workflow_events
                        WHERE execution_id = (SELECT id FROM updated)
                    )
                    INSERT INTO workflow_events (id, execution_id, sequence_num, state_name, event_type, payload, created_at)
                    SELECT ?, updated.id, next_seq.seq, ?, ?, ?, ?
                    FROM updated, next_seq
                    """.trimIndent()
                ).use { ps ->
                    ps.setString(1, execution.currentState)
                    ps.setString(2, execution.status.name)
                    ps.setObject(3, toJsonb(execution.contextData))
                    ps.setTimestamp(4, execution.timeoutAt?.let { Timestamp.from(it) })
                    ps.setTimestamp(5, Timestamp.from(now))
                    ps.setObject(6, execution.id)
                    ps.setLong(7, execution.version)
                    ps.setObject(8, UuidV7.generate())
                    ps.setString(9, stateName)
                    ps.setString(10, eventType.name)
                    ps.setObject(11, toJsonb(payload))
                    ps.setTimestamp(12, Timestamp.from(now))
                    ps.executeUpdate()
                }

                if (inserted == 0) {
                    throw OptimisticLockException(
                        "Concurrent modification detected for executionId=${execution.id} expectedVersion=${execution.version}"
                    )
                }

                execution.copy(
                    version = execution.version + 1,
                    updatedAt = now
                )
            }
        }
    }

    override suspend fun tryRecordResumeIdempotency(idempotencyKey: String, executionId: UUID): Boolean {
        return withContext(Dispatchers.IO) {
            dataSource.connection.use { conn ->
                conn.prepareStatement(
                    """
                    INSERT INTO resume_idempotency (idempotency_key, execution_id)
                    VALUES (?, ?)
                    ON CONFLICT (idempotency_key) DO NOTHING
                    """.trimIndent()
                ).use { ps ->
                    ps.setString(1, idempotencyKey)
                    ps.setObject(2, executionId)
                    ps.executeUpdate() > 0
                }
            }
        }
    }

    override suspend fun claimExpiredExecutions(limit: Int): List<Execution> {
        return withContext(Dispatchers.IO) {
            inTransaction { conn ->
                val claimed = conn.prepareStatement(
                    """
                    SELECT id, workflow_name, workflow_version, idempotency_key, correlation_id,
                           current_state, status, context_data::text AS context_json, timeout_at, trace_id,
                           version, created_at, updated_at
                    FROM workflow_executions
                    WHERE status = 'WAITING_ASYNC' AND timeout_at <= NOW()
                    ORDER BY timeout_at ASC
                    FOR UPDATE SKIP LOCKED
                    LIMIT ?
                    """.trimIndent()
                ).use { ps ->
                    ps.setInt(1, limit)
                    ps.executeQuery().use { rs ->
                        buildList {
                            while (rs.next()) add(rs.toExecution())
                        }
                    }
                }

                val now = Instant.now()
                if (claimed.isNotEmpty()) {
                    conn.prepareStatement(
                        """
                        UPDATE workflow_executions
                        SET status = 'RUNNING', timeout_at = NULL, version = version + 1, updated_at = ?
                        WHERE id = ?
                        """.trimIndent()
                    ).use { ps ->
                        for (exec in claimed) {
                            ps.setTimestamp(1, Timestamp.from(now))
                            ps.setObject(2, exec.id)
                            ps.addBatch()
                        }
                        ps.executeBatch()
                    }
                }

                claimed.map {
                    it.copy(
                        status = ExecutionStatus.RUNNING,
                        timeoutAt = null,
                        version = it.version + 1,
                        updatedAt = now
                    )
                }
            }
        }
    }

    override suspend fun claimStuckExecutions(staleThresholdMs: Long, limit: Int): List<Execution> {
        return withContext(Dispatchers.IO) {
            inTransaction { conn ->
                val claimed = conn.prepareStatement(
                    """
                    SELECT id, workflow_name, workflow_version, idempotency_key, correlation_id,
                           current_state, status, context_data::text AS context_json, timeout_at, trace_id,
                           version, created_at, updated_at
                    FROM workflow_executions
                    WHERE status IN ('RUNNING', 'COMPENSATING')
                      AND updated_at <= NOW() - (? * INTERVAL '1 millisecond')
                    ORDER BY updated_at ASC
                    FOR UPDATE SKIP LOCKED
                    LIMIT ?
                    """.trimIndent()
                ).use { ps ->
                    ps.setLong(1, staleThresholdMs)
                    ps.setInt(2, limit)
                    ps.executeQuery().use { rs ->
                        buildList {
                            while (rs.next()) add(rs.toExecution())
                        }
                    }
                }

                val now = Instant.now()
                if (claimed.isNotEmpty()) {
                    conn.prepareStatement(
                        """
                        UPDATE workflow_executions
                        SET version = version + 1, updated_at = ?
                        WHERE id = ?
                        """.trimIndent()
                    ).use { ps ->
                        for (exec in claimed) {
                            ps.setTimestamp(1, Timestamp.from(now))
                            ps.setObject(2, exec.id)
                            ps.addBatch()
                        }
                        ps.executeBatch()
                    }
                }

                claimed.map {
                    it.copy(
                        version = it.version + 1,
                        updatedAt = now
                    )
                }
            }
        }
    }

    private fun selectByIdempotencyKey(conn: Connection, idempotencyKey: String): Execution? {
        return conn.prepareStatement(
            """
            SELECT id, workflow_name, workflow_version, idempotency_key, correlation_id,
                   current_state, status, context_data::text AS context_json, timeout_at, trace_id,
                   version, created_at, updated_at
            FROM workflow_executions
            WHERE idempotency_key = ?
            """.trimIndent()
        ).use { ps ->
            ps.setString(1, idempotencyKey)
            ps.executeQuery().use { rs ->
                if (rs.next()) rs.toExecution() else null
            }
        }
    }

    private fun insertEvent(conn: Connection, event: ExecutionEvent) {
        conn.prepareStatement(
            """
            INSERT INTO workflow_events (id, execution_id, sequence_num, state_name, event_type, payload, created_at)
            VALUES (?, ?, ?, ?, ?, ?, ?)
            """.trimIndent()
        ).use { ps ->
            ps.setObject(1, event.id)
            ps.setObject(2, event.executionId)
            ps.setInt(3, event.sequenceNum)
            ps.setString(4, event.stateName)
            ps.setString(5, event.eventType.name)
            ps.setObject(6, toJsonb(event.payload))
            ps.setTimestamp(7, Timestamp.from(event.createdAt))
            ps.executeUpdate()
        }
    }

    private fun <T> inTransaction(block: (Connection) -> T): T {
        dataSource.connection.use { conn ->
            val prevAutoCommit = conn.autoCommit
            conn.autoCommit = false
            try {
                val result = block(conn)
                conn.commit()
                return result
            } catch (e: Exception) {
                runCatching { conn.rollback() }
                throw e
            } finally {
                runCatching { conn.autoCommit = prevAutoCommit }
            }
        }
    }

    private fun toJsonb(obj: JsonObject): PGobject {
        return PGobject().apply {
            type = "jsonb"
            value = json.encodeToString(JsonObject.serializer(), obj)
        }
    }

    private fun ResultSet.toExecution(): Execution {
        val contextJson = getString("context_json") ?: "{}"
        return Execution(
            id = getObject("id", UUID::class.java),
            workflowName = getString("workflow_name"),
            workflowVersion = getString("workflow_version"),
            idempotencyKey = getString("idempotency_key"),
            correlationId = getString("correlation_id"),
            currentState = getString("current_state"),
            status = ExecutionStatus.valueOf(getString("status")),
            contextData = json.decodeFromString(JsonObject.serializer(), contextJson),
            timeoutAt = getTimestamp("timeout_at")?.toInstant(),
            traceId = getString("trace_id"),
            version = getLong("version"),
            createdAt = getTimestamp("created_at").toInstant(),
            updatedAt = getTimestamp("updated_at").toInstant()
        )
    }

    private fun ResultSet.toExecutionEvent(): ExecutionEvent {
        val payloadJson = getString("payload_json") ?: "{}"
        return ExecutionEvent(
            id = getObject("id", UUID::class.java),
            executionId = getObject("execution_id", UUID::class.java),
            sequenceNum = getInt("sequence_num"),
            stateName = getString("state_name"),
            eventType = EventType.valueOf(getString("event_type")),
            payload = json.decodeFromString(JsonObject.serializer(), payloadJson),
            createdAt = getTimestamp("created_at").toInstant()
        )
    }
}
