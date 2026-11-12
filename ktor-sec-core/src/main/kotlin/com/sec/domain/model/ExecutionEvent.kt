package com.sec.domain.model

import kotlinx.serialization.json.JsonObject
import java.time.Instant
import java.util.UUID

data class ExecutionEvent(
    val id: UUID,
    val executionId: UUID,
    val sequenceNum: Int,
    val stateName: String,
    val eventType: EventType,
    val payload: JsonObject,
    val createdAt: Instant
)
