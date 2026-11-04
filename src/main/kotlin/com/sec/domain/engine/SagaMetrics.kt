package com.sec.domain.engine

import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import java.util.concurrent.TimeUnit

class SagaMetrics(
    private val registry: MeterRegistry = SimpleMeterRegistry()
) {
    fun recordExecutionStarted(workflow: String) {
        registry.counter("ktor_sec_executions_started_total", "workflow", workflow).increment()
    }

    fun recordExecutionFinished(workflow: String, status: String) {
        registry.counter("ktor_sec_executions_finished_total", "workflow", workflow, "status", status).increment()
    }

    fun recordCompensation(workflow: String, result: String) {
        registry.counter("ktor_sec_compensations_total", "workflow", workflow, "result", result).increment()
    }

    fun recordStepDuration(workflow: String, state: String, durationMs: Long) {
        registry.timer("ktor_sec_step_duration_seconds", "workflow", workflow, "state", state)
            .record(durationMs, TimeUnit.MILLISECONDS)
    }
}
