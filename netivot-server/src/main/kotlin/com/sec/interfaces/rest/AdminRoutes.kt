package com.sec.interfaces.rest

import com.sec.application.usecase.AdminOperationsUseCase
import com.sec.contracts.ForceCompensateRequest
import com.sec.domain.engine.MermaidRenderer
import com.sec.domain.model.ExecutionStatus
import com.sec.domain.model.WorkflowNotFoundException
import com.sec.domain.port.DefinitionRepository
import com.sec.infrastructure.security.AuthPrincipalKey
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

fun Route.adminRoutes(
    adminOperationsUseCase: AdminOperationsUseCase,
    definitionRepository: DefinitionRepository,
    json: Json = Json { ignoreUnknownKeys = true }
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

            val list = adminOperationsUseCase.listExecutions(status, workflowName, tenantId, query, limit, offset)
                .map { it.toSnapshotResponse() }
            call.respond(HttpStatusCode.OK, list)
        }

        post("/executions/{executionId}/compensate") {
            val executionId = parseUuid(call.parameters["executionId"])
            val tenantId = call.attributes.getOrNull(AuthPrincipalKey)?.tenantId
            val raw = call.receiveText()
            val req = if (raw.isBlank()) ForceCompensateRequest() else json.decodeFromString(ForceCompensateRequest.serializer(), raw)
            val updated = adminOperationsUseCase.forceCompensate(executionId, req.reason, tenantId)
            call.respond(HttpStatusCode.OK, updated.toSnapshotResponse())
        }

        post("/executions/{executionId}/retry") {
            val executionId = parseUuid(call.parameters["executionId"])
            val tenantId = call.attributes.getOrNull(AuthPrincipalKey)?.tenantId
            val updated = adminOperationsUseCase.retryExecution(executionId, tenantId)
            call.respond(HttpStatusCode.OK, updated.toSnapshotResponse())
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
}

private fun parseUuid(raw: String?): UUID {
    if (raw.isNullOrBlank()) throw IllegalArgumentException("Missing executionId path parameter")
    return runCatching { UUID.fromString(raw) }.getOrElse {
        throw IllegalArgumentException("Invalid UUID format: '$raw'")
    }
}
