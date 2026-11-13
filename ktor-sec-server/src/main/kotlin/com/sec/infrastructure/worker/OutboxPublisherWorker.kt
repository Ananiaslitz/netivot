package com.sec.infrastructure.worker

import com.sec.domain.port.OutboxDispatcherPort
import com.sec.domain.port.OutboxRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.slf4j.LoggerFactory

class OutboxPublisherWorker(
    private val outboxRepository: OutboxRepository,
    private val outboxDispatcher: OutboxDispatcherPort,
    private val pollIntervalMs: Long = 500L,
    private val batchLimit: Int = 50
) {
    private val logger = LoggerFactory.getLogger(OutboxPublisherWorker::class.java)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null

    fun start() {
        if (job?.isActive == true) return
        logger.info("Starting OutboxPublisherWorker pollIntervalMs={} batchLimit={}", pollIntervalMs, batchLimit)
        job = scope.launch {
            while (isActive) {
                try {
                    val pending = outboxRepository.claimPending(batchLimit)
                    for (msg in pending) {
                        val delivered = runCatching { outboxDispatcher.publish(msg) }.getOrDefault(false)
                        if (delivered) {
                            outboxRepository.markPublished(msg.id)
                        } else {
                            outboxRepository.markFailedAttempt(msg.id)
                        }
                    }
                } catch (e: Exception) {
                    logger.error("Error in OutboxPublisherWorker loop: {}", e.message, e)
                }
                delay(pollIntervalMs)
            }
        }
    }

    fun stop() {
        logger.info("Stopping OutboxPublisherWorker")
        job?.cancel()
        job = null
    }
}
