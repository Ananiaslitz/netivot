package com.sec.domain.port

import com.sec.domain.model.UuidV7
import kotlinx.serialization.json.JsonObject
import java.time.Instant
import java.util.UUID

enum class TaskStatus {
    PENDING,
    LEASED,
    COMPLETED,
    FAILED
}

data class WorkflowTask(
    val id: UUID = UuidV7.generate(),
    val tenantId: String,
    val queueName: String,
    val executionId: UUID,
    val stateName: String,
    val taskToken: UUID = UuidV7.generate(),
    val payload: JsonObject,
    val status: TaskStatus = TaskStatus.PENDING,
    val workerId: String? = null,
    val leaseExpiresAt: Instant? = null,
    val createdAt: Instant = Instant.now(),
    val updatedAt: Instant = Instant.now()
)

interface TaskQueueRepository {
    suspend fun enqueue(task: WorkflowTask): WorkflowTask
    suspend fun findById(taskId: UUID): WorkflowTask? = null
    suspend fun poll(tenantId: String, queueName: String, workerId: String, leaseMs: Long = 30_000L): WorkflowTask?
    suspend fun heartbeat(taskId: UUID, taskToken: UUID, leaseMs: Long = 30_000L): Boolean
    suspend fun complete(taskId: UUID, taskToken: UUID): WorkflowTask?
    suspend fun fail(taskId: UUID, taskToken: UUID): WorkflowTask?
}

data class WorkflowSignal(
    val id: UUID = UuidV7.generate(),
    val tenantId: String,
    val correlationId: String,
    val signalName: String,
    val payload: JsonObject,
    val consumedAt: Instant? = null,
    val createdAt: Instant = Instant.now()
)

interface SignalRepository {
    suspend fun sendSignal(tenantId: String, correlationId: String, signalName: String, payload: JsonObject): WorkflowSignal
    suspend fun consumeNextSignal(tenantId: String, correlationId: String, signalName: String): WorkflowSignal?
    suspend fun listSignals(tenantId: String, correlationId: String): List<WorkflowSignal>
}
