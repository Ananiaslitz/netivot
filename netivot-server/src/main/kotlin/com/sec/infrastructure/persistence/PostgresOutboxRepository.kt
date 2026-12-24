package com.sec.infrastructure.persistence

import com.sec.domain.model.EventType
import com.sec.domain.model.OutboxMessage
import com.sec.domain.model.OutboxStatus
import com.sec.domain.port.OutboxRepository
import com.sec.infrastructure.security.SensitiveDataProtector
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID
import javax.sql.DataSource

class PostgresOutboxRepository(
    private val dataSource: DataSource,
    private val json: Json = Json { ignoreUnknownKeys = true },
    private val dataProtector: SensitiveDataProtector = SensitiveDataProtector()
) : OutboxRepository {

    override suspend fun claimPending(limit: Int): List<OutboxMessage> {
        return withContext(Dispatchers.IO) {
            dataSource.connection.use { conn ->
                val prev = conn.autoCommit
                conn.autoCommit = false
                try {
                    val claimed = conn.prepareStatement(
                        """
                        SELECT id, execution_id, event_type, payload::text AS payload_json, status, attempts, created_at, published_at
                        FROM workflow_outbox
                        WHERE status = 'PENDING'
                           OR (status = 'PROCESSING' AND claimed_at <= NOW() - INTERVAL '60 seconds')
                        ORDER BY created_at ASC
                        FOR UPDATE SKIP LOCKED
                        LIMIT ?
                        """.trimIndent()
                    ).use { ps ->
                        ps.setInt(1, limit)
                        ps.executeQuery().use { rs ->
                            buildList {
                                while (rs.next()) {
                                    add(mapOutboxRow(rs))
                                }
                            }
                        }
                    }

                    if (claimed.isNotEmpty()) {
                        val now = Instant.now()
                        conn.prepareStatement(
                            "UPDATE workflow_outbox SET status = 'PROCESSING', claimed_at = ? WHERE id = ?"
                        ).use { ps ->
                            for (msg in claimed) {
                                ps.setTimestamp(1, Timestamp.from(now))
                                ps.setObject(2, msg.id)
                                ps.addBatch()
                            }
                            ps.executeBatch()
                        }
                    }

                    conn.commit()
                    claimed.map { it.copy(status = OutboxStatus.PROCESSING, claimedAt = now) }
                } catch (e: Exception) {
                    runCatching { conn.rollback() }
                    throw e
                } finally {
                    runCatching { conn.autoCommit = prev }
                }
            }
        }
    }

    override suspend fun markPublished(id: UUID, claimedAt: Instant?) {
        withContext(Dispatchers.IO) {
            dataSource.connection.use { conn ->
                val sql = if (claimedAt != null) {
                    "UPDATE workflow_outbox SET status = 'PUBLISHED', published_at = ? WHERE id = ? AND status = 'PROCESSING' AND claimed_at = ?"
                } else {
                    "UPDATE workflow_outbox SET status = 'PUBLISHED', published_at = ? WHERE id = ? AND status = 'PROCESSING'"
                }
                conn.prepareStatement(sql).use { ps ->
                    ps.setTimestamp(1, Timestamp.from(Instant.now()))
                    ps.setObject(2, id)
                    if (claimedAt != null) ps.setTimestamp(3, Timestamp.from(claimedAt))
                    ps.executeUpdate()
                }
            }
        }
    }

    override suspend fun markFailedAttempt(id: UUID, maxAttempts: Int, claimedAt: Instant?) {
        withContext(Dispatchers.IO) {
            dataSource.connection.use { conn ->
                val sql = if (claimedAt != null) {
                    """
                    UPDATE workflow_outbox
                    SET attempts = attempts + 1,
                        claimed_at = NULL,
                        status = CASE WHEN attempts + 1 >= ? THEN 'DEAD_LETTER' ELSE 'PENDING' END
                    WHERE id = ? AND status = 'PROCESSING' AND claimed_at = ?
                    """.trimIndent()
                } else {
                    """
                    UPDATE workflow_outbox
                    SET attempts = attempts + 1,
                        claimed_at = NULL,
                        status = CASE WHEN attempts + 1 >= ? THEN 'DEAD_LETTER' ELSE 'PENDING' END
                    WHERE id = ? AND status = 'PROCESSING'
                    """.trimIndent()
                }
                conn.prepareStatement(sql).use { ps ->
                    ps.setInt(1, maxAttempts)
                    ps.setObject(2, id)
                    if (claimedAt != null) ps.setTimestamp(3, Timestamp.from(claimedAt))
                    ps.executeUpdate()
                }
            }
        }
    }

    override suspend fun listDeadLettered(limit: Int): List<OutboxMessage> = withContext(Dispatchers.IO) {
        dataSource.connection.use { conn ->
            conn.prepareStatement(
                """
                SELECT id, execution_id, event_type, payload::text AS payload_json, status, attempts, created_at, published_at
                FROM workflow_outbox
                WHERE status = 'DEAD_LETTER'
                ORDER BY created_at DESC
                LIMIT ?
                """.trimIndent()
            ).use { ps ->
                ps.setInt(1, limit.coerceIn(1, 500))
                ps.executeQuery().use { rs ->
                    buildList {
                        while (rs.next()) add(mapOutboxRow(rs))
                    }
                }
            }
        }
    }

    override suspend fun replayDeadLettered(id: UUID?, limit: Int): Int = withContext(Dispatchers.IO) {
        dataSource.connection.use { conn ->
            if (id != null) {
                conn.prepareStatement(
                    """
                    UPDATE workflow_outbox
                    SET status = 'PENDING', attempts = 0, claimed_at = NULL
                    WHERE id = ? AND status = 'DEAD_LETTER'
                    """.trimIndent()
                ).use { ps ->
                    ps.setObject(1, id)
                    ps.executeUpdate()
                }
            } else {
                conn.prepareStatement(
                    """
                    UPDATE workflow_outbox
                    SET status = 'PENDING', attempts = 0, claimed_at = NULL
                    WHERE id IN (
                        SELECT id FROM workflow_outbox
                        WHERE status = 'DEAD_LETTER'
                        ORDER BY created_at ASC
                        LIMIT ?
                    )
                    """.trimIndent()
                ).use { ps ->
                    ps.setInt(1, limit.coerceIn(1, 1000))
                    ps.executeUpdate()
                }
            }
        }
    }

    override suspend fun purgePublishedOlderThan(olderThanHours: Int, batchSize: Int): Int = withContext(Dispatchers.IO) {
        dataSource.connection.use { conn ->
            conn.prepareStatement(
                """
                DELETE FROM workflow_outbox
                WHERE id IN (
                    SELECT id FROM workflow_outbox
                    WHERE status = 'PUBLISHED'
                      AND published_at <= NOW() - (? * INTERVAL '1 hour')
                    ORDER BY published_at ASC
                    LIMIT ?
                )
                """.trimIndent()
            ).use { ps ->
                ps.setInt(1, olderThanHours.coerceAtLeast(1))
                ps.setInt(2, batchSize.coerceIn(1, 5000))
                ps.executeUpdate()
            }
        }
    }

    private fun mapOutboxRow(rs: java.sql.ResultSet): OutboxMessage = OutboxMessage(
        id = rs.getObject("id", UUID::class.java),
        executionId = rs.getObject("execution_id", UUID::class.java),
        eventType = EventType.valueOf(rs.getString("event_type")),
        payload = dataProtector.unprotectFromStorage(rs.getString("payload_json") ?: "{}"),
        status = OutboxStatus.valueOf(rs.getString("status")),
        attempts = rs.getInt("attempts"),
        createdAt = rs.getTimestamp("created_at").toInstant(),
        publishedAt = rs.getTimestamp("published_at")?.toInstant()
    )
}
