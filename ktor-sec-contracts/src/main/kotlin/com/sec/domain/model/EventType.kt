package com.sec.domain.model

import kotlinx.serialization.Serializable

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
