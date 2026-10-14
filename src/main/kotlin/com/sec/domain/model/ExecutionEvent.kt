package com.sec.domain.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import java.time.Instant
import java.util.UUID

@Serializable
enum class EventType {
    WORKFLOW_STARTED,
    STEP_OK,
    STEP_FAILED,
    ASYNC_WAITING,
    ASYNC_RESUMED,
    TIMED_OUT,
    COMPENSATION_STARTED,
    COMPENSATED,
    COMPENSATION_FAILED,
    WORKFLOW_COMPLETED,
    WORKFLOW_FAILED
}

data class ExecutionEvent(
    val id: UUID,
    val executionId: UUID,
    val sequenceNum: Int,
    val stateName: String,
    val eventType: EventType,
    val payload: JsonObject,
    val createdAt: Instant
)
