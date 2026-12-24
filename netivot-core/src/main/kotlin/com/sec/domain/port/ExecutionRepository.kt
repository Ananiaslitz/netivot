package com.sec.domain.port

import com.sec.domain.model.EventType
import com.sec.domain.model.Execution
import com.sec.domain.model.ExecutionEvent
import kotlinx.serialization.json.JsonObject
import java.util.UUID

interface ExecutionRepository {
    suspend fun create(execution: Execution, initialEvent: ExecutionEvent): Execution
    suspend fun findById(id: UUID): Execution?
    suspend fun findByIdempotencyKey(tenantId: String, idempotencyKey: String): Execution?
    suspend fun findByCorrelationId(correlationId: String): Execution?
    suspend fun findByCorrelationId(tenantId: String, correlationId: String): Execution? = findByCorrelationId(correlationId)
    suspend fun findEvents(executionId: UUID): List<ExecutionEvent>
    suspend fun findCompletedStepsDescending(executionId: UUID): List<ExecutionEvent>
    suspend fun updateAndAppendEvent(
        execution: Execution,
        stateName: String,
        eventType: EventType,
        payload: JsonObject
    ): Execution
    suspend fun resumeWithIdempotency(
        execution: Execution,
        stateName: String,
        payload: JsonObject,
        idempotencyKey: String?
    ): Execution? = updateAndAppendEvent(execution, stateName, EventType.ASYNC_RESUMED, payload)
    suspend fun hasResumeIdempotency(idempotencyKey: String, executionId: UUID, tenantId: String = "default"): Boolean = false
    suspend fun renewLease(executionId: UUID, expectedVersion: Long): Boolean = false
    suspend fun claimExpiredExecutions(limit: Int = 50): List<Execution>
    suspend fun claimStuckExecutions(staleThresholdMs: Long, limit: Int = 50): List<Execution>
    suspend fun listExecutions(
        status: com.sec.domain.model.ExecutionStatus? = null,
        workflowName: String? = null,
        tenantId: String? = null,
        query: String? = null,
        limit: Int = 50,
        offset: Int = 0,
        cursorCreatedAt: java.time.Instant? = null,
        cursorId: UUID? = null
    ): List<Execution>
    suspend fun countByStatus(
        workflowName: String? = null,
        tenantId: String? = null
    ): Map<com.sec.domain.model.ExecutionStatus, Long> = emptyMap()
    suspend fun deleteExpiredTerminalExecutions(olderThanDays: Int, batchSize: Int = 500): Int
}
