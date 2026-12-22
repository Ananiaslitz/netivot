package com.sec.infrastructure.worker

import com.sec.application.usecase.ProcessStuckExecutionsUseCase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.slf4j.LoggerFactory

class ReaperWorker(
    private val processStuckExecutionsUseCase: ProcessStuckExecutionsUseCase,
    private val pollIntervalMs: Long = 5_000L,
    private val staleThresholdMs: Long = 60_000L,
    private val batchLimit: Int = 50
) {
    private val logger = LoggerFactory.getLogger(ReaperWorker::class.java)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null

    fun start() {
        if (job?.isActive == true) return
        logger.info(
            "Starting ReaperWorker with pollIntervalMs={} staleThresholdMs={} batchLimit={}",
            pollIntervalMs, staleThresholdMs, batchLimit
        )
        job = scope.launch {
            while (isActive) {
                try {
                    processStuckExecutionsUseCase.recoverStuck(staleThresholdMs, batchLimit)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    logger.error("Error in ReaperWorker loop: {}", e.message, e)
                }
                delay(pollIntervalMs)
            }
        }
    }

    fun stop(drainTimeoutMs: Long = 5_000L) {
        logger.info("Stopping ReaperWorker")
        val current = job
        job = null
        if (current != null) {
            runBlocking { withTimeoutOrNull(drainTimeoutMs) { current.cancelAndJoin() } }
        }
    }
}
