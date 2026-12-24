package com.sec.domain.port

import com.sec.domain.model.OutboxMessage
import java.time.Instant
import java.util.UUID

interface OutboxRepository {
    suspend fun claimPending(limit: Int = 50): List<OutboxMessage>
    suspend fun markPublished(id: UUID, claimedAt: Instant? = null, fencingToken: UUID? = null)
    suspend fun markFailedAttempt(id: UUID, maxAttempts: Int = 5, claimedAt: Instant? = null, fencingToken: UUID? = null)
    suspend fun listDeadLettered(limit: Int = 50): List<OutboxMessage> = emptyList()
    suspend fun replayDeadLettered(id: UUID? = null, limit: Int = 100): Int = 0
    suspend fun purgePublishedOlderThan(olderThanHours: Int = 24, batchSize: Int = 1000): Int = 0
}

interface OutboxDispatcherPort {
    suspend fun publish(message: OutboxMessage): Boolean
}
