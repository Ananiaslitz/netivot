package com.sec.infrastructure.persistence

import com.sec.domain.model.EventType
import com.sec.domain.model.OutboxMessage
import com.sec.domain.model.OutboxStatus
import com.sec.domain.model.UuidV7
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
                        WITH pending_rows AS (
                            SELECT id, execution_id, event_type, payload::text AS payload_json, status, attempts, created_at, published_at
                            FROM workflow_outbox
                            WHERE status = 'PENDING' AND next_retry_at <= NOW()
                            ORDER BY created_at ASC
                            FOR UPDATE SKIP LOCKED
                            LIMIT ?
                        ),
                        stale_rows AS (
                            SELECT id, execution_id, event_type, payload::text AS payload_json, status, attempts, created_at, published_at
                            FROM workflow_outbox
                            WHERE status = 'PROCESSING' AND claimed_at <= NOW() - INTERVAL '60 seconds'
                            ORDER BY created_at ASC
                            FOR UPDATE SKIP LOCKED
                            LIMIT ?
                        )
                        SELECT id, execution_id, event_type, payload_json, status, attempts, created_at, published_at
                        FROM (
                            SELECT * FROM pending_rows
                            UNION ALL
                            SELECT * FROM stale_rows
                        ) AS combined
                        ORDER BY created_at ASC
                        LIMIT ?
                        """.trimIndent()
                    ).use { ps ->
                        ps.setInt(1, limit)
                        ps.setInt(2, limit)
                        ps.setInt(3, limit)
                        ps.executeQuery().use { rs ->
                            buildList {
                                while (rs.next()) {
                                    add(mapOutboxRow(rs))
                                }
                            }
                        }
                    }

                    val now = Instant.now()
                    val tokens = claimed.associate { it.id to UuidV7.generate() }
                    if (claimed.isNotEmpty()) {
                        conn.prepareStatement(
                            "UPDATE workflow_outbox SET status = 'PROCESSING', claimed_at = NOW(), fencing_token = ? WHERE id = ?"
                        ).use { ps ->
                            for (msg in claimed) {
                                ps.setObject(1, tokens.getValue(msg.id))
                                ps.setObject(2, msg.id)
                                ps.addBatch()
                            }
                            ps.executeBatch()
                        }
                    }

                    conn.commit()
                    claimed.map {
                        it.copy(
                            status = OutboxStatus.PROCESSING,
                            claimedAt = now,
                            fencingToken = tokens.getValue(it.id)
                        )
                    }
                } catch (e: Exception) {
                    runCatching { conn.rollback() }
                    throw e
                } finally {
                    runCatching { conn.autoCommit = prev }
                }
            }
        }
    }

    override suspend fun markPublished(id: UUID, claimedAt: Instant?, fencingToken: UUID?) {
        withContext(Dispatchers.IO) {
            dataSource.connection.use { conn ->
                val sql = when {
                    fencingToken != null ->
                        "UPDATE workflow_outbox SET status = 'PUBLISHED', published_at = NOW(), fencing_token = NULL WHERE id = ? AND status = 'PROCESSING' AND fencing_token = ?"
                    claimedAt != null ->
                        "UPDATE workflow_outbox SET status = 'PUBLISHED', published_at = NOW(), fencing_token = NULL WHERE id = ? AND status = 'PROCESSING' AND claimed_at = ?"
                    else ->
                        "UPDATE workflow_outbox SET status = 'PUBLISHED', published_at = NOW(), fencing_token = NULL WHERE id = ? AND status = 'PROCESSING'"
                }
                conn.prepareStatement(sql).use { ps ->
                    ps.setObject(1, id)
                    when {
                        fencingToken != null -> ps.setObject(2, fencingToken)
                        claimedAt != null -> ps.setTimestamp(2, Timestamp.from(claimedAt))
                    }
                    ps.executeUpdate()
                }
            }
        }
    }

    override suspend fun markFailedAttempt(id: UUID, maxAttempts: Int, claimedAt: Instant?, fencingToken: UUID?) {
        withContext(Dispatchers.IO) {
            dataSource.connection.use { conn ->
                val extraFilter = when {
                    fencingToken != null -> " AND fencing_token = ?"
                    claimedAt != null -> " AND claimed_at = ?"
                    else -> ""
                }
                val sql = """
                    UPDATE workflow_outbox
                    SET attempts = attempts + 1,
                        claimed_at = NULL,
                        fencing_token = NULL,
                        next_retry_at = NOW() + (POWER(2, LEAST(attempts, 6)) * INTERVAL '1 second'),
                        status = CASE WHEN attempts + 1 >= ? THEN 'DEAD_LETTER' ELSE 'PENDING' END
                    WHERE id = ? AND status = 'PROCESSING'$extraFilter
                """.trimIndent()
                conn.prepareStatement(sql).use { ps ->
                    ps.setInt(1, maxAttempts)
                    ps.setObject(2, id)
                    when {
                        fencingToken != null -> ps.setObject(3, fencingToken)
                        claimedAt != null -> ps.setTimestamp(3, Timestamp.from(claimedAt))
                    }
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
                    SET status = 'PENDING', attempts = 0, claimed_at = NULL, fencing_token = NULL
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
                    SET status = 'PENDING', attempts = 0, claimed_at = NULL, fencing_token = NULL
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
