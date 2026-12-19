package com.sec.infrastructure.worker

import com.sec.domain.port.ExecutionRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.slf4j.LoggerFactory

class RetentionWorker(
    private val executionRepository: ExecutionRepository,
    private val retentionDays: Int = 90,
    private val pollIntervalMs: Long = 3_600_000L, // 1 hour
    private val batchSize: Int = 500
) {
    private val logger = LoggerFactory.getLogger(RetentionWorker::class.java)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null

    fun start() {
        if (job?.isActive == true || retentionDays <= 0) return
        logger.info("Starting RetentionWorker retentionDays={} pollIntervalMs={}", retentionDays, pollIntervalMs)
        job = scope.launch {
            while (isActive) {
                try {
                    val deleted = executionRepository.deleteExpiredTerminalExecutions(retentionDays, batchSize)
                    if (deleted > 0) {
                        logger.info("RetentionWorker purged {} expired terminal executions", deleted)
                    }
                } catch (e: Exception) {
                    logger.error("Error in RetentionWorker: {}", e.message, e)
                }
                delay(pollIntervalMs)
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
    }
}
