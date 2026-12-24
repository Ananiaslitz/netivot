package com.sec.domain.model

import kotlinx.serialization.json.JsonObject
import java.time.Instant
import java.util.UUID

enum class OutboxStatus {
    PENDING,
    PROCESSING,
    PUBLISHED,
    DEAD_LETTER
}

data class OutboxMessage(
    val id: UUID,
    val executionId: UUID,
    val eventType: EventType,
    val payload: JsonObject,
    val status: OutboxStatus,
    val attempts: Int,
    val createdAt: Instant,
    val publishedAt: Instant? = null,
    val claimedAt: Instant? = null,
    val fencingToken: UUID? = null
)
