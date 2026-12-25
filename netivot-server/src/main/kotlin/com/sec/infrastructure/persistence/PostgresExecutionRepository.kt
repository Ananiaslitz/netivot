package com.sec.infrastructure.persistence

import com.sec.domain.model.EventType
import com.sec.domain.model.Execution
import com.sec.domain.model.ExecutionEvent
import com.sec.domain.model.ExecutionStatus
import com.sec.domain.model.OptimisticLockException
import com.sec.domain.model.UuidV7
import com.sec.domain.port.ExecutionRepository
import com.sec.infrastructure.security.SensitiveDataProtector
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
    private val json: Json = Json { ignoreUnknownKeys = true },
    private val dataProtector: SensitiveDataProtector = SensitiveDataProtector()
) : ExecutionRepository {

    override suspend fun create(execution: Execution, initialEvent: ExecutionEvent): Execution {
        return withContext(Dispatchers.IO) {
            inTransaction { conn ->
                val inserted = conn.prepareStatement(
                    """
                    INSERT INTO workflow_executions (
                        id, workflow_name, workflow_version, idempotency_key, correlation_id,
                        current_state, status, context_data, timeout_at, trace_id, tenant_id,
                        version, created_at, updated_at, parent_execution_id, parent_state_name
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    ON CONFLICT (tenant_id, idempotency_key) DO NOTHING
                    """.trimIndent()
                ).use { ps ->
                    ps.setObject(1, execution.id)
                    ps.setString(2, execution.workflowName)
                    ps.setString(3, execution.workflowVersion)
                    ps.setString(4, execution.idempotencyKey)
                    ps.setString(5, execution.correlationId)
                    ps.setString(6, execution.currentState)
                    ps.setString(7, execution.status.name)
                    ps.setObject(8, toEncryptedJsonb(execution.contextData))
                    ps.setTimestamp(9, execution.timeoutAt?.let { Timestamp.from(it) })
                    ps.setString(10, execution.traceId)
                    ps.setString(11, execution.tenantId)
                    ps.setLong(12, execution.version)
                    ps.setTimestamp(13, Timestamp.from(execution.createdAt))
                    ps.setTimestamp(14, Timestamp.from(execution.updatedAt))
                    ps.setObject(15, execution.parentExecutionId)
                    ps.setString(16, execution.parentStateName)
                    ps.executeUpdate()
                }

                if (inserted == 0) {
                    return@inTransaction selectByIdempotencyKey(conn, execution.tenantId, execution.idempotencyKey)
                        ?: error("Execution conflict on tenant='${execution.tenantId}' idempotency_key='${execution.idempotencyKey}' but row not found")
                }

                insertEvent(conn, initialEvent)
                insertOutbox(conn, initialEvent.executionId, initialEvent.eventType, initialEvent.payload, initialEvent.createdAt)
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
                           tenant_id, version, created_at, updated_at, parent_execution_id, parent_state_name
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

    override suspend fun findByIdempotencyKey(tenantId: String, idempotencyKey: String): Execution? {
        return withContext(Dispatchers.IO) {
            dataSource.connection.use { conn ->
                selectByIdempotencyKey(conn, tenantId, idempotencyKey)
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
                           tenant_id, version, created_at, updated_at, parent_execution_id, parent_state_name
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

    override suspend fun findByCorrelationId(tenantId: String, correlationId: String): Execution? {
        return withContext(Dispatchers.IO) {
            dataSource.connection.use { conn ->
                conn.prepareStatement(
                    """
                    SELECT id, workflow_name, workflow_version, idempotency_key, correlation_id,
                           current_state, status, context_data::text AS context_json, timeout_at, trace_id,
                           tenant_id, version, created_at, updated_at, parent_execution_id, parent_state_name
                    FROM workflow_executions
                    WHERE tenant_id = ? AND correlation_id = ?
                    """.trimIndent()
                ).use { ps ->
                    ps.setString(1, tenantId)
                    ps.setString(2, correlationId)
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
                executeCasUpdateAndAppend(conn, execution, stateName, eventType, payload)
            }
        }
    }

    override suspend fun resumeWithIdempotency(
        execution: Execution,
        stateName: String,
        payload: JsonObject,
        idempotencyKey: String?
    ): Execution? {
        return withContext(Dispatchers.IO) {
            inTransaction { conn ->
                if (!idempotencyKey.isNullOrBlank()) {
                    val recorded = conn.prepareStatement(
                        """
                        INSERT INTO resume_idempotency (tenant_id, idempotency_key, execution_id)
                        VALUES (?, ?, ?)
                        ON CONFLICT (tenant_id, idempotency_key) DO NOTHING
                        """.trimIndent()
                    ).use { ps ->
                        ps.setString(1, execution.tenantId)
                        ps.setString(2, idempotencyKey)
                        ps.setObject(3, execution.id)
                        ps.executeUpdate() > 0
                    }
                    if (!recorded) {
                        return@inTransaction null
                    }
                }
                executeCasUpdateAndAppend(conn, execution, stateName, EventType.ASYNC_RESUMED, payload)
            }
        }
    }

    private fun executeCasUpdateAndAppend(
        conn: Connection,
        execution: Execution,
        stateName: String,
        eventType: EventType,
        payload: JsonObject
    ): Execution {
        val now = Instant.now()
        val auditPayload = toAuditJsonb(payload)
        val outboxPayload = toEncryptedJsonb(payload)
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
            ),
            inserted_event AS (
                INSERT INTO workflow_events (id, execution_id, sequence_num, state_name, event_type, payload, created_at)
                SELECT ?, updated.id, next_seq.seq, ?, ?, ?, ?
                FROM updated, next_seq
                RETURNING execution_id, event_type, created_at
            )
            INSERT INTO workflow_outbox (id, execution_id, event_type, payload, status, created_at)
            SELECT ?, execution_id, event_type, ?, 'PENDING', created_at
            FROM inserted_event
            """.trimIndent()
        ).use { ps ->
            ps.setString(1, execution.currentState)
            ps.setString(2, execution.status.name)
            ps.setObject(3, toEncryptedJsonb(execution.contextData))
            ps.setTimestamp(4, execution.timeoutAt?.let { Timestamp.from(it) })
            ps.setTimestamp(5, Timestamp.from(now))
            ps.setObject(6, execution.id)
            ps.setLong(7, execution.version)
            ps.setObject(8, UuidV7.generate())
            ps.setString(9, stateName)
            ps.setString(10, eventType.name)
            ps.setObject(11, auditPayload)
            ps.setTimestamp(12, Timestamp.from(now))
            ps.setObject(13, UuidV7.generate())
            ps.setObject(14, outboxPayload)
            ps.executeUpdate()
        }

        if (inserted == 0) {
            throw OptimisticLockException(
                "Concurrent modification detected for executionId=${execution.id} expectedVersion=${execution.version}"
            )
        }

        return execution.copy(
            version = execution.version + 1,
            updatedAt = now
        )
    }

    override suspend fun hasResumeIdempotency(idempotencyKey: String, executionId: UUID, tenantId: String): Boolean {
        return withContext(Dispatchers.IO) {
            dataSource.connection.use { conn ->
                conn.prepareStatement(
                    "SELECT 1 FROM resume_idempotency WHERE tenant_id = ? AND idempotency_key = ? AND execution_id = ?"
                ).use { ps ->
                    ps.setString(1, tenantId)
                    ps.setString(2, idempotencyKey)
                    ps.setObject(3, executionId)
                    ps.executeQuery().use { rs -> rs.next() }
                }
            }
        }
    }

    override suspend fun renewLease(executionId: UUID, expectedVersion: Long): Boolean {
        return withContext(Dispatchers.IO) {
            dataSource.connection.use { conn ->
                conn.prepareStatement(
                    """
                    UPDATE workflow_executions
                    SET updated_at = NOW()
                    WHERE id = ? AND version = ? AND status IN ('RUNNING', 'COMPENSATING')
                    """.trimIndent()
                ).use { ps ->
                    ps.setObject(1, executionId)
                    ps.setLong(2, expectedVersion)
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
                           tenant_id, version, created_at, updated_at, parent_execution_id, parent_state_name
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
                        SET status = 'RUNNING', timeout_at = NULL, version = version + 1, updated_at = NOW()
                        WHERE id = ?
                        """.trimIndent()
                    ).use { ps ->
                        for (exec in claimed) {
                            ps.setObject(1, exec.id)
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
                           tenant_id, version, created_at, updated_at, parent_execution_id, parent_state_name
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
                        SET version = version + 1, updated_at = NOW()
                        WHERE id = ?
                        """.trimIndent()
                    ).use { ps ->
                        for (exec in claimed) {
                            ps.setObject(1, exec.id)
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

    override suspend fun listExecutions(
        status: ExecutionStatus?,
        workflowName: String?,
        tenantId: String?,
        query: String?,
        limit: Int,
        offset: Int,
        cursorCreatedAt: Instant?,
        cursorId: UUID?
    ): List<Execution> {
        return withContext(Dispatchers.IO) {
            val conditions = mutableListOf<String>()
            if (status != null) conditions.add("status = ?")
            if (!workflowName.isNullOrBlank()) conditions.add("workflow_name = ?")
            if (!tenantId.isNullOrBlank()) conditions.add("tenant_id = ?")
            val useKeyset = cursorCreatedAt != null && cursorId != null
            if (useKeyset) {
                conditions.add("(created_at, id) < (?, ?)")
            }
            val trimmedQuery = query?.trim()?.takeIf { it.isNotEmpty() }
            val queryUuid = trimmedQuery?.let { runCatching { UUID.fromString(it) }.getOrNull() }
            if (trimmedQuery != null) {
                if (queryUuid != null) {
                    conditions.add("(id = ? OR correlation_id ILIKE ? OR idempotency_key ILIKE ?)")
                } else {
                    conditions.add("(correlation_id ILIKE ? OR idempotency_key ILIKE ?)")
                }
            }
            val whereClause = if (conditions.isEmpty()) "" else "WHERE " + conditions.joinToString(" AND ")
            val paginationClause = if (useKeyset) "LIMIT ?" else "LIMIT ? OFFSET ?"

            dataSource.connection.use { conn ->
                conn.prepareStatement(
                    """
                    SELECT id, workflow_name, workflow_version, idempotency_key, correlation_id,
                           current_state, status, context_data::text AS context_json, timeout_at, trace_id,
                           tenant_id, version, created_at, updated_at, parent_execution_id, parent_state_name
                    FROM workflow_executions
                    $whereClause
                    ORDER BY created_at DESC, id DESC
                    $paginationClause
                    """.trimIndent()
                ).use { ps ->
                    var idx = 1
                    if (status != null) ps.setString(idx++, status.name)
                    if (!workflowName.isNullOrBlank()) ps.setString(idx++, workflowName)
                    if (!tenantId.isNullOrBlank()) ps.setString(idx++, tenantId)
                    if (useKeyset) {
                        ps.setTimestamp(idx++, Timestamp.from(cursorCreatedAt))
                        ps.setObject(idx++, cursorId)
                    }
                    if (trimmedQuery != null) {
                        val pattern = "%$trimmedQuery%"
                        if (queryUuid != null) {
                            ps.setObject(idx++, queryUuid)
                        }
                        ps.setString(idx++, pattern)
                        ps.setString(idx++, pattern)
                    }
                    ps.setInt(idx++, limit.coerceIn(1, 200))
                    if (!useKeyset) {
                        ps.setInt(idx, offset.coerceAtLeast(0))
                    }
                    ps.executeQuery().use { rs ->
                        buildList {
                            while (rs.next()) add(rs.toExecution())
                        }
                    }
                }
            }
        }
    }

    override suspend fun countByStatus(
        workflowName: String?,
        tenantId: String?
    ): Map<ExecutionStatus, Long> {
        return withContext(Dispatchers.IO) {
            val conditions = mutableListOf<String>()
            if (!workflowName.isNullOrBlank()) conditions.add("workflow_name = ?")
            if (!tenantId.isNullOrBlank()) conditions.add("tenant_id = ?")
            val whereClause = if (conditions.isEmpty()) "" else "WHERE " + conditions.joinToString(" AND ")

            dataSource.connection.use { conn ->
                conn.prepareStatement(
                    """
                    SELECT status, COUNT(*) AS cnt
                    FROM workflow_executions
                    $whereClause
                    GROUP BY status
                    """.trimIndent()
                ).use { ps ->
                    var idx = 1
                    if (!workflowName.isNullOrBlank()) ps.setString(idx++, workflowName)
                    if (!tenantId.isNullOrBlank()) ps.setString(idx, tenantId)
                    ps.executeQuery().use { rs ->
                        val result = mutableMapOf<ExecutionStatus, Long>()
                        while (rs.next()) {
                            val rawStatus = rs.getString("status")
                            runCatching { ExecutionStatus.valueOf(rawStatus) }.getOrNull()?.let { st ->
                                result[st] = rs.getLong("cnt")
                            }
                        }
                        result
                    }
                }
            }
        }
    }

    override suspend fun deleteExpiredTerminalExecutions(olderThanDays: Int, batchSize: Int): Int {
        return withContext(Dispatchers.IO) {
            dataSource.connection.use { conn ->
                conn.prepareStatement(
                    """
                    DELETE FROM workflow_executions
                    WHERE id IN (
                        SELECT id FROM workflow_executions
                        WHERE status IN ('COMPLETED', 'FAILED', 'COMPENSATED', 'COMPENSATION_FAILED')
                          AND updated_at <= NOW() - (? * INTERVAL '1 day')
                        ORDER BY updated_at ASC
                        LIMIT ?
                    )
                    """.trimIndent()
                ).use { ps ->
                    ps.setInt(1, olderThanDays)
                    ps.setInt(2, batchSize)
                    ps.executeUpdate()
                }
            }
        }
    }

    private fun selectByIdempotencyKey(conn: Connection, tenantId: String, idempotencyKey: String): Execution? {
        return conn.prepareStatement(
            """
            SELECT id, workflow_name, workflow_version, idempotency_key, correlation_id,
                   current_state, status, context_data::text AS context_json, timeout_at, trace_id,
                   tenant_id, version, created_at, updated_at, parent_execution_id, parent_state_name
            FROM workflow_executions
            WHERE tenant_id = ? AND idempotency_key = ?
            """.trimIndent()
        ).use { ps ->
            ps.setString(1, tenantId)
            ps.setString(2, idempotencyKey)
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
            ps.setObject(6, toAuditJsonb(event.payload))
            ps.setTimestamp(7, Timestamp.from(event.createdAt))
            ps.executeUpdate()
        }
    }

    private fun insertOutbox(
        conn: Connection,
        executionId: UUID,
        eventType: EventType,
        payload: JsonObject,
        createdAt: Instant
    ) {
        conn.prepareStatement(
            """
            INSERT INTO workflow_outbox (id, execution_id, event_type, payload, status, created_at)
            VALUES (?, ?, ?, ?, 'PENDING', ?)
            """.trimIndent()
        ).use { ps ->
            ps.setObject(1, UuidV7.generate())
            ps.setObject(2, executionId)
            ps.setString(3, eventType.name)
            ps.setObject(4, toEncryptedJsonb(payload))
            ps.setTimestamp(5, Timestamp.from(createdAt))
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

    private fun toEncryptedJsonb(obj: JsonObject): PGobject {
        val protected = dataProtector.encryptForStorage(obj)
        return PGobject().apply {
            type = "jsonb"
            value = json.encodeToString(JsonObject.serializer(), protected)
        }
    }

    private fun toAuditJsonb(obj: JsonObject): PGobject {
        val protected = dataProtector.protectAuditPayload(obj)
        return PGobject().apply {
            type = "jsonb"
            value = json.encodeToString(JsonObject.serializer(), protected)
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
            contextData = dataProtector.unprotectFromStorage(contextJson),
            timeoutAt = getTimestamp("timeout_at")?.toInstant(),
            traceId = getString("trace_id"),
            tenantId = getString("tenant_id") ?: "default",
            version = getLong("version"),
            createdAt = getTimestamp("created_at").toInstant(),
            updatedAt = getTimestamp("updated_at").toInstant(),
            parentExecutionId = getObject("parent_execution_id", UUID::class.java),
            parentStateName = getString("parent_state_name")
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
            payload = dataProtector.unprotectFromStorage(payloadJson),
            createdAt = getTimestamp("created_at").toInstant()
        )
    }
}
