package com.sec.interfaces.rest

import com.sec.application.usecase.AdminOperationsUseCase
import com.sec.contracts.ForceCompensateRequest
import com.sec.domain.engine.MermaidRenderer
import com.sec.domain.model.ExecutionStatus
import com.sec.domain.model.WorkflowNotFoundException
import com.sec.domain.port.AuditEntry
import com.sec.domain.port.AuditLogRepository
import com.sec.domain.port.DefinitionRepository
import com.sec.domain.port.PolicyEvaluatorPort
import com.sec.domain.port.PolicyInput
import com.sec.infrastructure.security.AuthPrincipalKey
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.request.receiveText
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.util.UUID

@Serializable
data class AdminStatsResponse(
    val total: Long,
    val counts: Map<String, Long>
)

@Serializable
data class DlqReplayResponse(
    val replayed: Int
)

@Serializable
data class OutboxMessageResponse(
    val id: String,
    val executionId: String,
    val eventType: String,
    val status: String,
    val attempts: Int,
    val createdAt: String
)

@Serializable
data class AuditEntryResponse(
    val id: String,
    val tenantId: String,
    val actor: String,
    val action: String,
    val resourceType: String,
    val resourceId: String,
    val details: JsonObject,
    val createdAt: String
)

fun Route.adminRoutes(
    adminOperationsUseCase: AdminOperationsUseCase,
    definitionRepository: DefinitionRepository,
    json: Json = Json { ignoreUnknownKeys = true },
    auditLogRepository: AuditLogRepository? = null,
    policyEvaluator: PolicyEvaluatorPort? = null
) {
    route("/v1/admin") {
        get("/stats") {
            val workflowName = call.request.queryParameters["workflow"]?.takeIf { it.isNotBlank() }
            val principalTenant = call.attributes.getOrNull(AuthPrincipalKey)?.tenantId
            val tenantId = principalTenant ?: call.request.queryParameters["tenant"]?.takeIf { it.isNotBlank() }
            val countsMap = adminOperationsUseCase.getStats(workflowName, tenantId)
            val total = countsMap.values.sum()
            val stringCounts = ExecutionStatus.entries.associate { it.name to (countsMap[it] ?: 0L) }
            call.respond(HttpStatusCode.OK, AdminStatsResponse(total = total, counts = stringCounts))
        }

        get("/executions") {
            val statusParam = call.request.queryParameters["status"]?.takeIf { it.isNotBlank() }
            val status = statusParam?.let {
                runCatching { ExecutionStatus.valueOf(it.uppercase()) }.getOrElse {
                    throw IllegalArgumentException("Invalid status filter: '$statusParam'")
                }
            }
            val workflowName = call.request.queryParameters["workflow"]?.takeIf { it.isNotBlank() }
            val principalTenant = call.attributes.getOrNull(AuthPrincipalKey)?.tenantId
            val tenantId = principalTenant ?: call.request.queryParameters["tenant"]?.takeIf { it.isNotBlank() }
            val query = call.request.queryParameters["query"] ?: call.request.queryParameters["q"]
            val limit = call.request.queryParameters["limit"]?.toIntOrNull() ?: 50
            val offset = call.request.queryParameters["offset"]?.toIntOrNull() ?: 0
            val cursorCreatedAt = call.request.queryParameters["cursor_created_at"]?.takeIf { it.isNotBlank() }?.let {
                runCatching { java.time.Instant.parse(it) }.getOrElse {
                    throw IllegalArgumentException("Invalid cursor_created_at ISO-8601 timestamp")
                }
            }
            val cursorId = call.request.queryParameters["cursor_id"]?.takeIf { it.isNotBlank() }?.let {
                runCatching { UUID.fromString(it) }.getOrElse {
                    throw IllegalArgumentException("Invalid cursor_id UUID")
                }
            }

            val list = adminOperationsUseCase.listExecutions(status, workflowName, tenantId, query, limit, offset, cursorCreatedAt, cursorId)
                .map { it.toSnapshotResponse() }
            call.respond(HttpStatusCode.OK, list)
        }

        post("/executions/{executionId}/compensate") {
            val executionId = parseUuid(call.parameters["executionId"])
            val principal = call.attributes.getOrNull(AuthPrincipalKey)
            val tenantId = principal?.tenantId
            if (policyEvaluator != null) {
                val decision = policyEvaluator.evaluate(
                    PolicyInput(
                        actor = principal?.subject ?: "anonymous",
                        tenantId = tenantId ?: "default",
                        action = "FORCE_COMPENSATE",
                        resource = "execution:$executionId",
                        roles = principal?.roles?.map { it.name }?.toSet() ?: emptySet()
                    )
                )
                if (!decision.allowed) throw SecurityException(decision.reason ?: "Policy denied")
            }
            val raw = call.receiveText()
            val req = if (raw.isBlank()) ForceCompensateRequest() else json.decodeFromString(ForceCompensateRequest.serializer(), raw)
            val updated = adminOperationsUseCase.forceCompensate(executionId, req.reason, tenantId)
            auditLogRepository?.record(
                AuditEntry(
                    tenantId = updated.tenantId,
                    actor = principal?.subject ?: "system",
                    action = "FORCE_COMPENSATE",
                    resourceType = "EXECUTION",
                    resourceId = executionId.toString(),
                    details = JsonObject(mapOf("reason" to JsonPrimitive(req.reason)))
                )
            )
            call.respond(HttpStatusCode.OK, updated.toSnapshotResponse())
        }

        post("/executions/{executionId}/retry") {
            val executionId = parseUuid(call.parameters["executionId"])
            val principal = call.attributes.getOrNull(AuthPrincipalKey)
            val tenantId = principal?.tenantId
            val updated = adminOperationsUseCase.retryExecution(executionId, tenantId)
            auditLogRepository?.record(
                AuditEntry(
                    tenantId = updated.tenantId,
                    actor = principal?.subject ?: "system",
                    action = "RETRY_EXECUTION",
                    resourceType = "EXECUTION",
                    resourceId = executionId.toString()
                )
            )
            call.respond(HttpStatusCode.OK, updated.toSnapshotResponse())
        }

        post("/executions/replay-failed") {
            val workflowName = call.request.queryParameters["workflow"]?.takeIf { it.isNotBlank() }
            val principal = call.attributes.getOrNull(AuthPrincipalKey)
            val tenantId = principal?.tenantId
            val limit = call.request.queryParameters["limit"]?.toIntOrNull() ?: 50
            val replayed = adminOperationsUseCase.replayCompensationFailed(workflowName, tenantId, limit)
            auditLogRepository?.record(
                AuditEntry(
                    tenantId = tenantId ?: "default",
                    actor = principal?.subject ?: "system",
                    action = "REPLAY_COMPENSATION_FAILED",
                    resourceType = "EXECUTION",
                    resourceId = workflowName ?: "*",
                    details = JsonObject(mapOf("count" to JsonPrimitive(replayed.size)))
                )
            )
            call.respond(
                HttpStatusCode.OK,
                buildJsonObject {
                    put("replayed", JsonPrimitive(replayed.size))
                    put("execution_ids", kotlinx.serialization.json.JsonArray(replayed.map { JsonPrimitive(it.id.toString()) }))
                }
            )
        }

        get("/outbox/dlq") {
            val principal = call.attributes.getOrNull(AuthPrincipalKey)
            if (principal != null && principal.tenantId != "default") {
                throw SecurityException("Global outbox DLQ inspection requires platform admin ('default')")
            }
            val limit = call.request.queryParameters["limit"]?.toIntOrNull() ?: 50
            val items = adminOperationsUseCase.listDeadLetteredOutbox(limit).map {
                OutboxMessageResponse(
                    id = it.id.toString(),
                    executionId = it.executionId.toString(),
                    eventType = it.eventType.name,
                    status = it.status.name,
                    attempts = it.attempts,
                    createdAt = it.createdAt.toString()
                )
            }
            call.respond(HttpStatusCode.OK, items)
        }

        post("/outbox/dlq/replay") {
            val principal = call.attributes.getOrNull(AuthPrincipalKey)
            if (principal != null && principal.tenantId != "default") {
                throw SecurityException("Global outbox DLQ replay requires platform admin ('default')")
            }
            val idParam = call.request.queryParameters["id"]?.takeIf { it.isNotBlank() }?.let { parseUuid(it) }
            val limit = call.request.queryParameters["limit"]?.toIntOrNull() ?: 100
            val count = adminOperationsUseCase.replayDeadLetteredOutbox(idParam, limit)
            auditLogRepository?.record(
                AuditEntry(
                    tenantId = principal?.tenantId ?: "default",
                    actor = principal?.subject ?: "system",
                    action = "REPLAY_OUTBOX_DLQ",
                    resourceType = "OUTBOX",
                    resourceId = idParam?.toString() ?: "*",
                    details = JsonObject(mapOf("replayed" to JsonPrimitive(count)))
                )
            )
            call.respond(HttpStatusCode.OK, DlqReplayResponse(replayed = count))
        }

        get("/audit") {
            val principalTenant = call.attributes.getOrNull(AuthPrincipalKey)?.tenantId
            val tenantId = principalTenant ?: call.request.queryParameters["tenant"]?.takeIf { it.isNotBlank() }
            val limit = call.request.queryParameters["limit"]?.toIntOrNull() ?: 50
            val entries = (auditLogRepository?.list(tenantId, limit) ?: emptyList()).map {
                AuditEntryResponse(
                    id = it.id.toString(),
                    tenantId = it.tenantId,
                    actor = it.actor,
                    action = it.action,
                    resourceType = it.resourceType,
                    resourceId = it.resourceId,
                    details = it.details,
                    createdAt = it.createdAt.toString()
                )
            }
            call.respond(HttpStatusCode.OK, entries)
        }

        get("/workflows/{workflowName}/mermaid") {
            val name = call.parameters["workflowName"]
                ?: throw IllegalArgumentException("Missing workflowName")
            val def = definitionRepository.findLatest(name)
                ?: throw WorkflowNotFoundException("Workflow '$name' not found")
            call.respondText(MermaidRenderer.render(def), ContentType.Text.Plain)
        }
    }

    get("/admin") {
        val html = Thread.currentThread().contextClassLoader
            .getResourceAsStream("admin/index.html")
            ?.bufferedReader(Charsets.UTF_8)
            ?.use { it.readText() }
            ?: return@get call.respondText("Admin console not found", status = HttpStatusCode.NotFound)

        call.respondText(html, ContentType.Text.Html)
    }

    get("/admin/assets/{file}") {
        val file = call.parameters["file"] ?: return@get call.respond(HttpStatusCode.NotFound)
        val (resourcePath, contentType) = when (file) {
            "tailwind.min.css" -> "admin/assets/tailwind.min.css" to ContentType.Text.CSS
            "mermaid.min.js" -> "admin/assets/mermaid.min.js" to ContentType.Application.JavaScript
            else -> return@get call.respond(HttpStatusCode.NotFound)
        }
        val content = Thread.currentThread().contextClassLoader
            .getResourceAsStream(resourcePath)
            ?.bufferedReader(Charsets.UTF_8)
            ?.use { it.readText() }
            ?: return@get call.respond(HttpStatusCode.NotFound)
        call.response.headers.append(io.ktor.http.HttpHeaders.CacheControl, "public, max-age=3600")
        call.respondText(content, contentType)
    }
}

private fun parseUuid(raw: String?): UUID {
    if (raw.isNullOrBlank()) throw IllegalArgumentException("Missing executionId path parameter")
    return runCatching { UUID.fromString(raw) }.getOrElse {
        throw IllegalArgumentException("Invalid UUID format: '$raw'")
    }
}
