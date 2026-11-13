package com.sec.interfaces.rest

import com.sec.contracts.ExecutionEventResponse
import com.sec.contracts.ExecutionSnapshotResponse
import com.sec.contracts.StateSummaryResponse
import com.sec.contracts.WorkflowSummaryResponse
import com.sec.domain.model.Execution
import com.sec.domain.model.ExecutionEvent
import com.sec.domain.model.WorkflowDefinition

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
