package com.sec.infrastructure.worker

import com.sec.domain.port.AuditLogRepository
import com.sec.domain.port.ExecutionRepository
import com.sec.domain.port.OutboxRepository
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

class RetentionWorker(
    private val executionRepository: ExecutionRepository,
    private val retentionDays: Int = 90,
    private val pollIntervalMs: Long = 3_600_000L, // 1 hour
    private val batchSize: Int = 500,
    private val outboxRepository: OutboxRepository? = null,
    private val outboxRetentionHours: Int = 24,
    private val auditLogRepository: AuditLogRepository? = null
) {
    private val logger = LoggerFactory.getLogger(RetentionWorker::class.java)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null

    fun start() {
        if (job?.isActive == true) return
        logger.info("Starting RetentionWorker retentionDays={} outboxRetentionHours={} pollIntervalMs={}", retentionDays, outboxRetentionHours, pollIntervalMs)
        job = scope.launch {
            while (isActive) {
                try {
                    if (retentionDays > 0) {
                        val deleted = executionRepository.deleteExpiredTerminalExecutions(retentionDays, batchSize)
                        if (deleted > 0) {
                            logger.info("RetentionWorker purged {} expired terminal executions", deleted)
                        }
                    }
                    val purgedOutbox = outboxRepository?.purgePublishedOlderThan(outboxRetentionHours, batchSize * 2) ?: 0
                    if (purgedOutbox > 0) {
                        logger.info("RetentionWorker purged {} published outbox rows", purgedOutbox)
                    }
                    auditLogRepository?.ensureNextMonthlyPartition()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    logger.error("Error in RetentionWorker: {}", e.message, e)
                }
                delay(pollIntervalMs)
            }
        }
    }

    fun stop(drainTimeoutMs: Long = 5_000L) {
        val current = job
        job = null
        if (current != null) {
            runBlocking { withTimeoutOrNull(drainTimeoutMs) { current.cancelAndJoin() } }
        }
    }
}
