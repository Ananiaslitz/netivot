package com.sec.infrastructure.worker

import com.sec.application.usecase.ProcessTimeoutsUseCase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.slf4j.LoggerFactory

class TimeoutSchedulerWorker(
    private val processTimeoutsUseCase: ProcessTimeoutsUseCase,
    private val pollIntervalMs: Long = 500L,
    private val batchLimit: Int = 50
) {
    private val logger = LoggerFactory.getLogger(TimeoutSchedulerWorker::class.java)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null

    fun start() {
        if (job?.isActive == true) return
        logger.info("Starting TimeoutSchedulerWorker with pollIntervalMs={} batchLimit={}", pollIntervalMs, batchLimit)
        job = scope.launch {
            while (isActive) {
                try {
                    processTimeoutsUseCase.processExpired(batchLimit)
                } catch (e: Exception) {
                    logger.error("Error in TimeoutSchedulerWorker loop: {}", e.message, e)
                }
                delay(pollIntervalMs)
            }
        }
    }

    fun stop() {
        logger.info("Stopping TimeoutSchedulerWorker")
        job?.cancel()
        job = null
    }
}
