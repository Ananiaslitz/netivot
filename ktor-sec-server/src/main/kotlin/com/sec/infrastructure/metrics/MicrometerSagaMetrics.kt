package com.sec.infrastructure.metrics

import com.sec.domain.port.SagaMetricsPort
import io.micrometer.core.instrument.MeterRegistry
import java.util.concurrent.TimeUnit

class MicrometerSagaMetrics(
    private val registry: MeterRegistry
) : SagaMetricsPort {
    override fun recordExecutionStarted(workflow: String) {
        registry.counter("ktor_sec_executions_started_total", "workflow", workflow).increment()
    }

    override fun recordExecutionFinished(workflow: String, status: String) {
        registry.counter("ktor_sec_executions_finished_total", "workflow", workflow, "status", status).increment()
    }

    override fun recordCompensation(workflow: String, result: String) {
        registry.counter("ktor_sec_compensations_total", "workflow", workflow, "result", result).increment()
    }

    override fun recordStepDuration(workflow: String, state: String, durationMs: Long) {
        registry.timer("ktor_sec_step_duration_seconds", "workflow", workflow, "state", state)
            .record(durationMs, TimeUnit.MILLISECONDS)
    }

    override fun recordFlagEvaluation(flagKey: String, variant: String, reason: String) {
        registry.counter(
            "ktor_sec_flag_evaluations_total",
            "flag", flagKey,
            "variant", variant,
            "reason", reason
        ).increment()
    }
}
