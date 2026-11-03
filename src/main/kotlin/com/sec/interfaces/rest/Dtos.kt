package com.sec.interfaces.rest

import com.sec.domain.model.EventType
import com.sec.domain.model.Execution
import com.sec.domain.model.ExecutionEvent
import com.sec.domain.model.ExecutionStatus
import com.sec.domain.model.WorkflowDefinition
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

@Serializable
data class ResumeRequest(
    val event: String,
    val data: JsonObject = JsonObject(emptyMap())
)

@Serializable
data class ExecutionSnapshotResponse(
    @SerialName("execution_id")
    val executionId: String,
    @SerialName("workflow_name")
    val workflowName: String,
    @SerialName("workflow_version")
    val workflowVersion: String,
    @SerialName("idempotency_key")
    val idempotencyKey: String,
    @SerialName("correlation_id")
    val correlationId: String,
    @SerialName("current_state")
    val currentState: String,
    val status: ExecutionStatus,
    @SerialName("context_data")
    val contextData: JsonObject,
    @SerialName("timeout_at")
    val timeoutAt: String? = null,
    @SerialName("trace_id")
    val traceId: String? = null,
    @SerialName("tenant_id")
    val tenantId: String = "default",
    val version: Long = 1L,
    @SerialName("created_at")
    val createdAt: String,
    @SerialName("updated_at")
    val updatedAt: String
)

@Serializable
data class ExecutionEventResponse(
    val id: String,
    @SerialName("sequence_num")
    val sequenceNum: Int,
    @SerialName("state_name")
    val stateName: String,
    @SerialName("event_type")
    val eventType: EventType,
    val payload: JsonObject,
    @SerialName("created_at")
    val createdAt: String
)

@Serializable
data class ExecutionDetailsResponse(
    val execution: ExecutionSnapshotResponse,
    val events: List<ExecutionEventResponse>
)

@Serializable
data class StateSummaryResponse(
    val name: String,
    val type: String,
    @SerialName("has_compensation")
    val hasCompensation: Boolean,
    val transitions: List<String>
)

@Serializable
data class WorkflowSummaryResponse(
    val name: String,
    val version: String,
    @SerialName("initial_state")
    val initialState: String,
    @SerialName("checksum_sha256")
    val checksumSha256: String,
    val states: List<StateSummaryResponse>
)

@Serializable
data class ErrorResponse(
    val error: String,
    val message: String
)

fun Execution.toSnapshotResponse(): ExecutionSnapshotResponse = ExecutionSnapshotResponse(
    executionId = id.toString(),
    workflowName = workflowName,
    workflowVersion = workflowVersion,
    idempotencyKey = idempotencyKey,
    correlationId = correlationId,
    currentState = currentState,
    status = status,
    contextData = contextData,
    timeoutAt = timeoutAt?.toString(),
    traceId = traceId,
    tenantId = tenantId,
    version = version,
    createdAt = createdAt.toString(),
    updatedAt = updatedAt.toString()
)

fun ExecutionEvent.toResponse(): ExecutionEventResponse = ExecutionEventResponse(
    id = id.toString(),
    sequenceNum = sequenceNum,
    stateName = stateName,
    eventType = eventType,
    payload = payload,
    createdAt = createdAt.toString()
)

fun WorkflowDefinition.toSummaryResponse(): WorkflowSummaryResponse = WorkflowSummaryResponse(
    name = name,
    version = version,
    initialState = initialState,
    checksumSha256 = checksumSha256,
    states = states.values.map { node ->
        StateSummaryResponse(
            name = node.name,
            type = node.type.name.lowercase(),
            hasCompensation = node.compensation != null,
            transitions = node.transitions.map { it.target }
        )
    }
)
