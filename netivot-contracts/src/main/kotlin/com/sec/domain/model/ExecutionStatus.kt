package com.sec.domain.model

import kotlinx.serialization.Serializable

@Serializable
enum class ExecutionStatus {
    RUNNING,
    WAITING_ASYNC,
    COMPLETED,
    FAILED,
    COMPENSATING,
    COMPENSATED,
    COMPENSATION_FAILED;

    fun isTerminal(): Boolean =
        this == COMPLETED || this == FAILED || this == COMPENSATED || this == COMPENSATION_FAILED
}
