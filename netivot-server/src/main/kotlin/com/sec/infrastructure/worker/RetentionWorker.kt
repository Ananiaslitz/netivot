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
                        var totalDeleted = 0
                        var loops = 0
                        do {
                            val deleted = executionRepository.deleteExpiredTerminalExecutions(retentionDays, batchSize)
                            totalDeleted += deleted
                            loops++
                        } while (deleted == batchSize && loops < 20)
                        if (totalDeleted > 0) {
                            logger.info("RetentionWorker purged {} expired terminal executions", totalDeleted)
                        }
                    }
                    if (outboxRepository != null) {
                        var totalOutbox = 0
                        var loops = 0
                        val outboxBatch = batchSize * 2
                        do {
                            val purged = outboxRepository.purgePublishedOlderThan(outboxRetentionHours, outboxBatch)
                            totalOutbox += purged
                            loops++
                        } while (purged == outboxBatch && loops < 20)
                        if (totalOutbox > 0) {
                            logger.info("RetentionWorker purged {} published outbox rows", totalOutbox)
                        }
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
