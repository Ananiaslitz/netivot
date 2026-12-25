package com.sec.infrastructure.persistence

import com.sec.domain.port.TaskQueueRepository
import com.sec.domain.port.TaskStatus
import com.sec.domain.port.WorkflowTask
import com.sec.infrastructure.security.SensitiveDataProtector
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID
import javax.sql.DataSource

class PostgresTaskQueueRepository(
    private val dataSource: DataSource,
    private val json: Json = Json { ignoreUnknownKeys = true },
    private val dataProtector: SensitiveDataProtector = SensitiveDataProtector()
) : TaskQueueRepository {

    override suspend fun enqueue(task: WorkflowTask): WorkflowTask = withContext(Dispatchers.IO) {
        val protectedPayload = dataProtector.encryptForStorage(task.payload)
        dataSource.connection.use { conn ->
            conn.prepareStatement(
                """
                INSERT INTO workflow_task_queue (
                    id, tenant_id, queue_name, execution_id, state_name, task_token, payload, status, created_at, updated_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?::jsonb, ?, NOW(), NOW())
                """.trimIndent()
            ).use { ps ->
                ps.setObject(1, task.id)
                ps.setString(2, task.tenantId)
                ps.setString(3, task.queueName)
                ps.setObject(4, task.executionId)
                ps.setString(5, task.stateName)
                ps.setObject(6, task.taskToken)
                ps.setString(7, json.encodeToString(JsonObject.serializer(), protectedPayload))
                ps.setString(8, task.status.name)
                ps.executeUpdate()
            }
        }
        task
    }

    override suspend fun findById(taskId: UUID): WorkflowTask? = withContext(Dispatchers.IO) {
        dataSource.connection.use { conn ->
            conn.prepareStatement(
                """
                SELECT id, tenant_id, queue_name, execution_id, state_name, task_token, payload::text AS payload_json,
                       status, worker_id, lease_expires_at, created_at, updated_at
                FROM workflow_task_queue
                WHERE id = ?
                """.trimIndent()
            ).use { ps ->
                ps.setObject(1, taskId)
                ps.executeQuery().use { rs ->
                    if (!rs.next()) null
                    else WorkflowTask(
                        id = rs.getObject("id", UUID::class.java),
                        tenantId = rs.getString("tenant_id"),
                        queueName = rs.getString("queue_name"),
                        executionId = rs.getObject("execution_id", UUID::class.java),
                        stateName = rs.getString("state_name"),
                        taskToken = rs.getObject("task_token", UUID::class.java),
                        payload = dataProtector.unprotectFromStorage(rs.getString("payload_json") ?: "{}"),
                        status = TaskStatus.valueOf(rs.getString("status")),
                        workerId = rs.getString("worker_id"),
                        leaseExpiresAt = rs.getTimestamp("lease_expires_at")?.toInstant(),
                        createdAt = rs.getTimestamp("created_at").toInstant(),
                        updatedAt = rs.getTimestamp("updated_at").toInstant()
                    )
                }
            }
        }
    }

    override suspend fun poll(
        tenantId: String,
        queueName: String,
        workerId: String,
        leaseMs: Long
    ): WorkflowTask? = withContext(Dispatchers.IO) {
        dataSource.connection.use { conn ->
            val prev = conn.autoCommit
            conn.autoCommit = false
            try {
                val claimed = conn.prepareStatement(
                    """
                    WITH pending_candidate AS (
                        SELECT id
                        FROM workflow_task_queue
                        WHERE tenant_id = ? AND queue_name = ? AND status = 'PENDING'
                        ORDER BY created_at ASC
                        FOR UPDATE SKIP LOCKED
                        LIMIT 1
                    ),
                    stale_candidate AS (
                        SELECT id
                        FROM workflow_task_queue
                        WHERE tenant_id = ? AND queue_name = ? AND status = 'LEASED' AND lease_expires_at <= NOW()
                        ORDER BY created_at ASC
                        FOR UPDATE SKIP LOCKED
                        LIMIT 1
                    ),
                    chosen AS (
                        SELECT id FROM pending_candidate
                        UNION ALL
                        SELECT id FROM stale_candidate
                        LIMIT 1
                    )
                    SELECT t.id, t.tenant_id, t.queue_name, t.execution_id, t.state_name, t.task_token,
                           t.payload::text AS payload_json, t.created_at
                    FROM workflow_task_queue t
                    JOIN chosen c ON t.id = c.id
                    """.trimIndent()
                ).use { ps ->
                    ps.setString(1, tenantId)
                    ps.setString(2, queueName)
                    ps.setString(3, tenantId)
                    ps.setString(4, queueName)
                    ps.executeQuery().use { rs ->
                        if (!rs.next()) null
                        else WorkflowTask(
                            id = rs.getObject("id", UUID::class.java),
                            tenantId = rs.getString("tenant_id"),
                            queueName = rs.getString("queue_name"),
                            executionId = rs.getObject("execution_id", UUID::class.java),
                            stateName = rs.getString("state_name"),
                            taskToken = rs.getObject("task_token", UUID::class.java),
                            payload = dataProtector.unprotectFromStorage(rs.getString("payload_json") ?: "{}"),
                            status = TaskStatus.LEASED,
                            workerId = workerId,
                            leaseExpiresAt = Instant.now().plusMillis(leaseMs),
                            createdAt = rs.getTimestamp("created_at").toInstant(),
                            updatedAt = Instant.now()
                        )
                    }
                }

                if (claimed != null) {
                    val newToken = com.sec.domain.model.UuidV7.generate()
                    conn.prepareStatement(
                        """
                        UPDATE workflow_task_queue
                        SET status = 'LEASED',
                            worker_id = ?,
                            task_token = ?,
                            lease_expires_at = NOW() + (? * INTERVAL '1 millisecond'),
                            updated_at = NOW()
                        WHERE id = ?
                        """.trimIndent()
                    ).use { ps ->
                        ps.setString(1, workerId)
                        ps.setObject(2, newToken)
                        ps.setLong(3, leaseMs.coerceAtLeast(1_000L))
                        ps.setObject(4, claimed.id)
                        ps.executeUpdate()
                    }
                    conn.commit()
                    claimed.copy(taskToken = newToken)
                } else {
                    conn.commit()
                    null
                }
            } catch (e: Exception) {
                runCatching { conn.rollback() }
                throw e
            } finally {
                runCatching { conn.autoCommit = prev }
            }
        }
    }

    override suspend fun heartbeat(taskId: UUID, taskToken: UUID, leaseMs: Long): Boolean = withContext(Dispatchers.IO) {
        dataSource.connection.use { conn ->
            conn.prepareStatement(
                """
                UPDATE workflow_task_queue
                SET lease_expires_at = NOW() + (? * INTERVAL '1 millisecond'),
                    updated_at = NOW()
                WHERE id = ? AND task_token = ? AND status = 'LEASED' AND lease_expires_at > NOW()
                """.trimIndent()
            ).use { ps ->
                ps.setLong(1, leaseMs.coerceAtLeast(1_000L))
                ps.setObject(2, taskId)
                ps.setObject(3, taskToken)
                ps.executeUpdate() > 0
            }
        }
    }

    override suspend fun complete(taskId: UUID, taskToken: UUID): WorkflowTask? = transitionTerminal(taskId, taskToken, TaskStatus.COMPLETED)

    override suspend fun fail(taskId: UUID, taskToken: UUID): WorkflowTask? = transitionTerminal(taskId, taskToken, TaskStatus.FAILED)

    private suspend fun transitionTerminal(taskId: UUID, taskToken: UUID, targetStatus: TaskStatus): WorkflowTask? =
        withContext(Dispatchers.IO) {
            dataSource.connection.use { conn ->
                conn.prepareStatement(
                    """
                    UPDATE workflow_task_queue
                    SET status = ?, updated_at = NOW()
                    WHERE id = ? AND task_token = ? AND status = 'LEASED'
                    RETURNING id, tenant_id, queue_name, execution_id, state_name, task_token, payload::text AS payload_json, worker_id, created_at, updated_at
                    """.trimIndent()
                ).use { ps ->
                    ps.setString(1, targetStatus.name)
                    ps.setObject(2, taskId)
                    ps.setObject(3, taskToken)
                    ps.executeQuery().use { rs ->
                        if (!rs.next()) null
                        else WorkflowTask(
                            id = rs.getObject("id", UUID::class.java),
                            tenantId = rs.getString("tenant_id"),
                            queueName = rs.getString("queue_name"),
                            executionId = rs.getObject("execution_id", UUID::class.java),
                            stateName = rs.getString("state_name"),
                            taskToken = rs.getObject("task_token", UUID::class.java),
                            payload = dataProtector.unprotectFromStorage(rs.getString("payload_json") ?: "{}"),
                            status = targetStatus,
                            workerId = rs.getString("worker_id"),
                            createdAt = rs.getTimestamp("created_at").toInstant(),
                            updatedAt = rs.getTimestamp("updated_at").toInstant()
                        )
                    }
                }
            }
        }
}
