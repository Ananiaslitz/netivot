package com.sec.interfaces.rest

import com.sec.application.usecase.ResumeAsyncWorkflowUseCase
import com.sec.domain.engine.MermaidRenderer
import com.sec.domain.model.ExecutionNotFoundException
import com.sec.domain.model.InvalidExecutionStateException
import com.sec.domain.port.ExecutionRepository
import com.sec.domain.port.HumanTask
import com.sec.domain.port.HumanTaskRepository
import com.sec.domain.port.HumanTaskStatus
import com.sec.infrastructure.security.AuthPrincipalKey
import com.sec.infrastructure.yaml.YamlWorkflowLoader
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
data class HumanTaskResponse(
    val id: String,
    @SerialName("tenant_id") val tenantId: String,
    @SerialName("execution_id") val executionId: String,
    @SerialName("state_name") val stateName: String,
    val title: String,
    val assignee: String? = null,
    @SerialName("candidate_groups") val candidateGroups: List<String> = emptyList(),
    @SerialName("form_schema") val formSchema: JsonObject = JsonObject(emptyMap()),
    val status: String,
    @SerialName("claimed_by") val claimedBy: String? = null,
    @SerialName("sla_expires_at") val slaExpiresAt: String? = null,
    @SerialName("created_at") val createdAt: String
)

@Serializable
data class ClaimHumanTaskRequest(val actor: String? = null)

@Serializable
data class CompleteHumanTaskRequest(
    val actor: String? = null,
    val approved: Boolean = true,
    @SerialName("form_data") val formData: JsonObject = JsonObject(emptyMap())
)

@Serializable
data class ValidateYamlRequest(val yaml: String)

@Serializable
data class ValidateYamlResponse(
    val valid: Boolean,
    val name: String? = null,
    val version: String? = null,
    val mermaid: String? = null,
    val error: String? = null
)

fun Route.humanTaskAndStudioRoutes(
    humanTaskRepository: HumanTaskRepository,
    resumeAsyncWorkflowUseCase: ResumeAsyncWorkflowUseCase,
    executionRepository: ExecutionRepository,
    yamlLoader: YamlWorkflowLoader,
    json: Json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
) {
    route("/v1/human-tasks") {
        get {
            val principal = call.attributes.getOrNull(AuthPrincipalKey)
            val headerTenant = call.request.header("X-Tenant-Id")?.takeIf { it.isNotBlank() }
            if (principal != null && headerTenant != null && headerTenant != principal.tenantId) {
                throw SecurityException("Tenant mismatch")
            }
            val tenantId = principal?.tenantId ?: headerTenant ?: "default"
            val statusParam = call.request.queryParameters["status"]?.takeIf { it.isNotBlank() }
            val status = statusParam?.let { HumanTaskStatus.valueOf(it.uppercase()) }
            val assignee = call.request.queryParameters["assignee"]?.takeIf { it.isNotBlank() }
            val limit = call.request.queryParameters["limit"]?.toIntOrNull() ?: 50

            val tasks = humanTaskRepository.listInbox(tenantId, status, assignee, limit).map { it.toResponse() }
            call.respond(HttpStatusCode.OK, tasks)
        }

        post("/{taskId}/claim") {
            val taskId = UUID.fromString(call.parameters["taskId"])
            val principal = call.attributes.getOrNull(AuthPrincipalKey)
            val headerTenant = call.request.header("X-Tenant-Id")?.takeIf { it.isNotBlank() }
            if (principal != null && headerTenant != null && headerTenant != principal.tenantId) {
                throw SecurityException("Tenant mismatch")
            }
            val tenantId = principal?.tenantId ?: headerTenant
            val raw = call.receiveText()
            val req = if (raw.isBlank()) ClaimHumanTaskRequest() else json.decodeFromString(ClaimHumanTaskRequest.serializer(), raw)
            val actor = principal?.subject ?: req.actor?.takeIf { it.isNotBlank() } ?: "operator"
            val claimed = humanTaskRepository.claim(taskId, actor, tenantId)
                ?: throw InvalidExecutionStateException("Human task '$taskId' not found, claimed by another operator, or already completed")
            call.respond(HttpStatusCode.OK, claimed.toResponse())
        }

        post("/{taskId}/complete") {
            val taskId = UUID.fromString(call.parameters["taskId"])
            val principal = call.attributes.getOrNull(AuthPrincipalKey)
            val headerTenant = call.request.header("X-Tenant-Id")?.takeIf { it.isNotBlank() }
            if (principal != null && headerTenant != null && headerTenant != principal.tenantId) {
                throw SecurityException("Tenant mismatch")
            }
            val tenantId = principal?.tenantId ?: headerTenant
            val raw = call.receiveText()
            val req = if (raw.isBlank()) CompleteHumanTaskRequest() else json.decodeFromString(CompleteHumanTaskRequest.serializer(), raw)
            val actor = principal?.subject ?: req.actor?.takeIf { it.isNotBlank() } ?: "operator"
            val completed = humanTaskRepository.complete(taskId, actor, req.approved, req.formData, tenantId)
                ?: throw InvalidExecutionStateException("Human task '$taskId' not found, claimed by another operator, or already completed")
            val exec = executionRepository.findById(completed.executionId)
                ?: throw ExecutionNotFoundException("Execution '${completed.executionId}' not found")
            val event = if (req.approved) "HUMAN_APPROVED" else "HUMAN_REJECTED"
            val overlay = buildJsonObject {
                put("human_task_id", JsonPrimitive(completed.id.toString()))
                put("approved", JsonPrimitive(req.approved))
                put("completed_by", JsonPrimitive(actor))
                put("form_data", req.formData)
            }
            val updated = resumeAsyncWorkflowUseCase.execute(
                correlationId = exec.correlationId,
                event = event,
                data = overlay,
                idempotencyKey = "human-task:$taskId",
                tenantId = completed.tenantId
            )
            call.respond(HttpStatusCode.OK, updated.toSnapshotResponse())
        }
    }

    post("/v1/admin/workflows/validate") {
        val req = json.decodeFromString(ValidateYamlRequest.serializer(), call.receiveText())
        val response = try {
            val def = yamlLoader.parseAndValidate(req.yaml)
            ValidateYamlResponse(
                valid = true,
                name = def.name,
                version = def.version,
                mermaid = MermaidRenderer.render(def)
            )
        } catch (e: Exception) {
            ValidateYamlResponse(valid = false, error = e.message ?: "Invalid YAML")
        }
        call.respond(HttpStatusCode.OK, response)
    }
}

private fun HumanTask.toResponse() = HumanTaskResponse(
    id = id.toString(),
    tenantId = tenantId,
    executionId = executionId.toString(),
    stateName = stateName,
    title = title,
    assignee = assignee,
    candidateGroups = candidateGroups,
    formSchema = formSchema,
    status = status.name,
    claimedBy = claimedBy,
    slaExpiresAt = slaExpiresAt?.toString(),
    createdAt = createdAt.toString()
)
