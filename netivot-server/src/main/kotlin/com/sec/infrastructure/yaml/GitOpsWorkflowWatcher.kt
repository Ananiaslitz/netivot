package com.sec.infrastructure.yaml

import com.sec.domain.port.DefinitionRepository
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
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Watches an external directory (e.g., mounted Kubernetes ConfigMap) for workflow YAML updates
 * and safely validates/upserts new versions into DefinitionRepository (GitOps hot-reload).
 */
class GitOpsWorkflowWatcher(
    private val directoryPath: String,
    private val yamlLoader: YamlWorkflowLoader,
    private val definitionRepository: DefinitionRepository,
    private val pollIntervalMs: Long = 5_000L
) {
    private val logger = LoggerFactory.getLogger(GitOpsWorkflowWatcher::class.java)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lastModifiedByFile = ConcurrentHashMap<String, Long>()
    private var job: Job? = null

    suspend fun syncOnce(): Int {
        val dir = File(directoryPath)
        if (!dir.exists() || !dir.isDirectory) return 0

        val files = dir.listFiles { f ->
            f.isFile && (f.name.endsWith(".yml") || f.name.endsWith(".yaml"))
        }?.sortedBy { it.name }.orEmpty()

        var reloaded = 0
        for (file in files) {
            val mtime = file.lastModified()
            val prev = lastModifiedByFile[file.name]
            if (prev != null && prev == mtime) continue

            try {
                val def = yamlLoader.parseAndValidate(file.readText(Charsets.UTF_8))
                definitionRepository.upsertAndVerify(def)
                lastModifiedByFile[file.name] = mtime
                reloaded++
                logger.info("GitOps reloaded workflow {}@{} from {}", def.name, def.version, file.absolutePath)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.error("GitOps failed to reload {}: {}", file.name, e.message)
            }
        }
        return reloaded
    }

    fun start() {
        if (job?.isActive == true) return
        logger.info("Starting GitOpsWorkflowWatcher dir={} pollIntervalMs={}", directoryPath, pollIntervalMs)
        job = scope.launch {
            while (isActive) {
                try {
                    syncOnce()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    logger.error("Error in GitOpsWorkflowWatcher loop: {}", e.message, e)
                }
                delay(pollIntervalMs)
            }
        }
    }

    fun stop(drainTimeoutMs: Long = 3_000L) {
        val current = job
        job = null
        if (current != null) {
            runBlocking { withTimeoutOrNull(drainTimeoutMs) { current.cancelAndJoin() } }
        }
    }
}
