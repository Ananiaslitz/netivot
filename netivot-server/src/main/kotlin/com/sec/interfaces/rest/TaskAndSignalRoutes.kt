package com.sec.interfaces.rest

import com.sec.application.usecase.AdminOperationsUseCase
import com.sec.application.usecase.ResumeAsyncWorkflowUseCase
import com.sec.domain.model.ExecutionNotFoundException
import com.sec.domain.model.InvalidExecutionStateException
import com.sec.domain.port.AuditEntry
import com.sec.domain.port.AuditLogRepository
import com.sec.domain.port.ExecutionRepository
import com.sec.domain.port.SignalRepository
import com.sec.domain.port.TaskQueueRepository
import com.sec.infrastructure.security.AuthPrincipalKey
import io.ktor.http.HttpStatusCode
import io.ktor.server.request.header
import io.ktor.server.request.receiveText
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import java.util.UUID

@Serializable
data class PollTaskHttpRequest(
    @SerialName("queue_name") val queueName: String,
    @SerialName("worker_id") val workerId: String,
    @SerialName("lease_ms") val leaseMs: Long = 30_000L
)

@Serializable
data class PollTaskHttpResponse(
    val found: Boolean,
    @SerialName("task_id") val taskId: String? = null,
    @SerialName("task_token") val taskToken: String? = null,
    @SerialName("execution_id") val executionId: String? = null,
    @SerialName("state_name") val stateName: String? = null,
    val payload: JsonObject? = null
)

@Serializable
data class TaskTokenHttpRequest(
    @SerialName("task_token") val taskToken: String,
    @SerialName("lease_ms") val leaseMs: Long = 30_000L,
    val result: JsonObject = JsonObject(emptyMap()),
    @SerialName("error_message") val errorMessage: String? = null
)

@Serializable
data class ResetExecutionHttpRequest(
    @SerialName("target_sequence") val targetSequence: Int
)

fun Route.taskAndSignalRoutes(
    taskQueueRepository: TaskQueueRepository,
    signalRepository: SignalRepository,
    resumeAsyncWorkflowUseCase: ResumeAsyncWorkflowUseCase,
    executionRepository: ExecutionRepository,
    adminOperationsUseCase: AdminOperationsUseCase,
    auditLogRepository: AuditLogRepository? = null,
    json: Json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
) {
    route("/v1/tasks") {
        post("/poll") {
            val principal = call.attributes.getOrNull(AuthPrincipalKey)
            val headerTenant = call.request.header("X-Tenant-Id")?.takeIf { it.isNotBlank() }
            if (principal != null && headerTenant != null && headerTenant != principal.tenantId) {
                throw SecurityException("Tenant mismatch")
            }
            val tenantId = principal?.tenantId ?: headerTenant ?: "default"
            val req = json.decodeFromString(PollTaskHttpRequest.serializer(), call.receiveText())
            val task = taskQueueRepository.poll(tenantId, req.queueName, req.workerId, req.leaseMs)
            if (task == null) {
                call.respond(HttpStatusCode.OK, PollTaskHttpResponse(found = false))
            } else {
                call.respond(
                    HttpStatusCode.OK,
                    PollTaskHttpResponse(
                        found = true,
                        taskId = task.id.toString(),
                        taskToken = task.taskToken.toString(),
                        executionId = task.executionId.toString(),
                        stateName = task.stateName,
                        payload = task.payload
                    )
                )
            }
        }

        post("/{taskId}/heartbeat") {
            val taskId = UUID.fromString(call.parameters["taskId"])
            val principal = call.attributes.getOrNull(AuthPrincipalKey)
            val headerTenant = call.request.header("X-Tenant-Id")?.takeIf { it.isNotBlank() }
            if (principal != null && headerTenant != null && headerTenant != principal.tenantId) {
                throw SecurityException("Tenant mismatch")
            }
            val effectiveTenant = principal?.tenantId ?: headerTenant
            if (effectiveTenant != null) {
                val existing = taskQueueRepository.findById(taskId)
                if (existing != null && existing.tenantId != effectiveTenant) {
                    throw SecurityException("Tenant mismatch for task '$taskId'")
                }
            }
            val req = json.decodeFromString(TaskTokenHttpRequest.serializer(), call.receiveText())
            val token = UUID.fromString(req.taskToken)
            val renewed = taskQueueRepository.heartbeat(taskId, token, req.leaseMs)
            call.respond(HttpStatusCode.OK, mapOf("renewed" to renewed))
        }

        post("/{taskId}/complete") {
            val taskId = UUID.fromString(call.parameters["taskId"])
            val principal = call.attributes.getOrNull(AuthPrincipalKey)
            val headerTenant = call.request.header("X-Tenant-Id")?.takeIf { it.isNotBlank() }
            if (principal != null && headerTenant != null && headerTenant != principal.tenantId) {
                throw SecurityException("Tenant mismatch")
            }
            val effectiveTenant = principal?.tenantId ?: headerTenant
            if (effectiveTenant != null) {
                val existing = taskQueueRepository.findById(taskId)
                if (existing != null && existing.tenantId != effectiveTenant) {
                    throw SecurityException("Tenant mismatch for task '$taskId'")
                }
            }
            val req = json.decodeFromString(TaskTokenHttpRequest.serializer(), call.receiveText())
            val token = UUID.fromString(req.taskToken)
            val task = taskQueueRepository.complete(taskId, token)
                ?: throw InvalidExecutionStateException("Task '$taskId' lease expired or token invalid")
            val exec = executionRepository.findById(task.executionId)
                ?: throw ExecutionNotFoundException("Execution '${task.executionId}' not found")
            val updated = resumeAsyncWorkflowUseCase.execute(
                correlationId = exec.correlationId,
                event = "TASK_COMPLETED",
                data = req.result,
                idempotencyKey = "task-complete:$taskId:$token",
                tenantId = task.tenantId
            )
            call.respond(HttpStatusCode.OK, updated.toSnapshotResponse())
        }

        post("/{taskId}/fail") {
            val taskId = UUID.fromString(call.parameters["taskId"])
            val principal = call.attributes.getOrNull(AuthPrincipalKey)
            val headerTenant = call.request.header("X-Tenant-Id")?.takeIf { it.isNotBlank() }
            if (principal != null && headerTenant != null && headerTenant != principal.tenantId) {
                throw SecurityException("Tenant mismatch")
            }
            val effectiveTenant = principal?.tenantId ?: headerTenant
            if (effectiveTenant != null) {
                val existing = taskQueueRepository.findById(taskId)
                if (existing != null && existing.tenantId != effectiveTenant) {
                    throw SecurityException("Tenant mismatch for task '$taskId'")
                }
            }
            val req = json.decodeFromString(TaskTokenHttpRequest.serializer(), call.receiveText())
            val token = UUID.fromString(req.taskToken)
            val task = taskQueueRepository.fail(taskId, token)
                ?: throw InvalidExecutionStateException("Task '$taskId' lease expired or token invalid")
            val exec = executionRepository.findById(task.executionId)
                ?: throw ExecutionNotFoundException("Execution '${task.executionId}' not found")
            val errData = buildJsonObject {
                put("error", JsonPrimitive(req.errorMessage ?: "Worker task failed"))
            }
            val updated = resumeAsyncWorkflowUseCase.execute(
                correlationId = exec.correlationId,
                event = "TASK_FAILED",
                data = errData,
                idempotencyKey = "task-fail:$taskId:$token",
                tenantId = task.tenantId
            )
            call.respond(HttpStatusCode.OK, updated.toSnapshotResponse())
        }
    }

    route("/v1/workflows/signals") {
        post("/{correlationId}/{signalName}") {
            val correlationId = call.parameters["correlationId"]
                ?: throw IllegalArgumentException("Missing correlationId")
            val signalName = call.parameters["signalName"]
                ?: throw IllegalArgumentException("Missing signalName")
            val principal = call.attributes.getOrNull(AuthPrincipalKey)
            val headerTenant = call.request.header("X-Tenant-Id")?.takeIf { it.isNotBlank() }
            if (principal != null && headerTenant != null && headerTenant != principal.tenantId) {
                throw SecurityException("Tenant mismatch")
            }
            val tenantId = principal?.tenantId ?: headerTenant ?: "default"
            val raw = call.receiveText()
            val payload = if (raw.isBlank()) JsonObject(emptyMap()) else json.decodeFromString(JsonObject.serializer(), raw)
            val signal = signalRepository.sendSignal(tenantId, correlationId, signalName, payload)
            call.respond(
                HttpStatusCode.Accepted,
                mapOf(
                    "signal_id" to signal.id.toString(),
                    "correlation_id" to correlationId,
                    "signal_name" to signalName,
                    "tenant_id" to tenantId
                )
            )
        }

        get("/{correlationId}") {
            val correlationId = call.parameters["correlationId"]
                ?: throw IllegalArgumentException("Missing correlationId")
            val principal = call.attributes.getOrNull(AuthPrincipalKey)
            val headerTenant = call.request.header("X-Tenant-Id")?.takeIf { it.isNotBlank() }
            if (principal != null && headerTenant != null && headerTenant != principal.tenantId) {
                throw SecurityException("Tenant mismatch")
            }
            val tenantId = principal?.tenantId ?: headerTenant ?: "default"
            val signals = signalRepository.listSignals(tenantId, correlationId).map {
                mapOf(
                    "id" to it.id.toString(),
                    "signal_name" to it.signalName,
                    "consumed_at" to (it.consumedAt?.toString() ?: ""),
                    "created_at" to it.createdAt.toString()
                )
            }
            call.respond(HttpStatusCode.OK, signals)
        }
    }

    post("/v1/admin/executions/{executionId}/reset") {
        val rawId = call.parameters["executionId"]
            ?: throw IllegalArgumentException("Missing executionId")
        val executionId = UUID.fromString(rawId)
        val principal = call.attributes.getOrNull(AuthPrincipalKey)
        val tenantId = principal?.tenantId
        val req = json.decodeFromString(ResetExecutionHttpRequest.serializer(), call.receiveText())
        val updated = adminOperationsUseCase.resetExecution(executionId, req.targetSequence, tenantId)
        auditLogRepository?.record(
            AuditEntry(
                tenantId = updated.tenantId,
                actor = principal?.subject ?: "anonymous",
                action = "RESET_EXECUTION",
                resourceType = "execution",
                resourceId = executionId.toString(),
                details = buildJsonObject {
                    put("target_sequence", JsonPrimitive(req.targetSequence))
                    put("resulting_status", JsonPrimitive(updated.status.name))
                }
            )
        )
        call.respond(HttpStatusCode.OK, updated.toSnapshotResponse())
    }
}
