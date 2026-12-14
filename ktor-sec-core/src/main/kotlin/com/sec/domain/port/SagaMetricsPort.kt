package com.sec.domain.port

interface SagaMetricsPort {
    fun recordExecutionStarted(workflow: String) {}
    fun recordExecutionFinished(workflow: String, status: String) {}
    fun recordCompensation(workflow: String, result: String) {}
    fun recordStepDuration(workflow: String, state: String, durationMs: Long) {}
    fun recordFlagEvaluation(flagKey: String, variant: String, reason: String) {}
}

object NoOpSagaMetrics : SagaMetricsPort
