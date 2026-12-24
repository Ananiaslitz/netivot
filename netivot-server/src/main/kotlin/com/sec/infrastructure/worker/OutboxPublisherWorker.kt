package com.sec.infrastructure.worker

import com.sec.domain.port.OutboxDispatcherPort
import com.sec.domain.port.OutboxRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import org.slf4j.LoggerFactory

class OutboxPublisherWorker(
    private val outboxRepository: OutboxRepository,
    private val outboxDispatcher: OutboxDispatcherPort,
    private val pollIntervalMs: Long = 500L,
    private val batchLimit: Int = 50,
    private val maxConcurrency: Int = 8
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
                    if (pending.isNotEmpty()) {
                        val sem = Semaphore(maxConcurrency.coerceAtLeast(1))
                        coroutineScope {
                            pending.map { msg ->
                                async {
                                    sem.withPermit {
                                        val delivered = try {
                                            outboxDispatcher.publish(msg)
                                        } catch (e: CancellationException) {
                                            throw e
                                        } catch (_: Exception) {
                                            false
                                        }
                                        if (delivered) {
                                            outboxRepository.markPublished(msg.id, msg.claimedAt, msg.fencingToken)
                                        } else {
                                            outboxRepository.markFailedAttempt(msg.id, claimedAt = msg.claimedAt, fencingToken = msg.fencingToken)
                                        }
                                    }
                                }
                            }.awaitAll()
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    logger.error("Error in OutboxPublisherWorker loop: {}", e.message, e)
                }
                delay(pollIntervalMs)
            }
        }
    }

    fun stop(drainTimeoutMs: Long = 5_000L) {
        logger.info("Stopping OutboxPublisherWorker")
        val current = job
        job = null
        if (current != null) {
            runBlocking { withTimeoutOrNull(drainTimeoutMs) { current.cancelAndJoin() } }
        }
    }
}
