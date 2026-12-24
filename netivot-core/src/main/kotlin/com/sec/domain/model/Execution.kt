package com.sec.domain.model

import kotlinx.serialization.json.JsonObject
import java.time.Instant
import java.util.UUID

data class Execution(
    val id: UUID,
    val workflowName: String,
    val workflowVersion: String,
    val idempotencyKey: String,
    val correlationId: String,
    val currentState: String,
    val status: ExecutionStatus,
    val contextData: JsonObject,
    val timeoutAt: Instant? = null,
    val traceId: String? = null,
    val tenantId: String = "default",
    val version: Long = 1L,
    val createdAt: Instant,
    val updatedAt: Instant,
    val parentExecutionId: UUID? = null,
    val parentStateName: String? = null
)
