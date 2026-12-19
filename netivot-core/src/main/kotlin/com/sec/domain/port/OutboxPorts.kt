package com.sec.domain.port

import com.sec.domain.model.OutboxMessage
import java.util.UUID

interface OutboxRepository {
    suspend fun claimPending(limit: Int = 50): List<OutboxMessage>
    suspend fun markPublished(id: UUID)
    suspend fun markFailedAttempt(id: UUID, maxAttempts: Int = 5)
}

interface OutboxDispatcherPort {
    suspend fun publish(message: OutboxMessage): Boolean
}
