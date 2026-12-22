package com.sec.interfaces.rest

import com.sec.application.usecase.ResumeAsyncWorkflowUseCase
import com.sec.application.usecase.StartWorkflowUseCase
import com.sec.contracts.ResumeRequest
import com.sec.domain.model.ExecutionStatus
import com.sec.domain.port.DefinitionRepository
import com.sec.infrastructure.security.AuthPrincipalKey
import com.sec.infrastructure.security.TenantRateLimiter
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.response.header
import io.ktor.server.request.header
import io.ktor.server.request.receive
import io.ktor.server.request.receiveText
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import java.util.UUID

fun Route.workflowRoutes(
    startWorkflowUseCase: StartWorkflowUseCase,
    resumeAsyncWorkflowUseCase: ResumeAsyncWorkflowUseCase,
    definitionRepository: DefinitionRepository,
    json: Json = Json { ignoreUnknownKeys = true },
    tenantRateLimiter: TenantRateLimiter? = null
) {
    route("/v1/workflows") {
        get {
            val workflows = definitionRepository.findAllLatest().map { it.toSummaryResponse() }
            call.respond(HttpStatusCode.OK, workflows)
        }

        post("/{workflowName}/executions") {
            val workflowName = call.parameters["workflowName"]
                ?: throw IllegalArgumentException("Missing workflowName path parameter")

            val idempotencyKey = call.request.header("Idempotency-Key")?.takeIf { it.isNotBlank() }
                ?: throw IllegalArgumentException("Header 'Idempotency-Key' is required")

            val correlationId = call.request.header("X-Correlation-Id")?.takeIf { it.isNotBlank() }
            val principalTenant = call.attributes.getOrNull(AuthPrincipalKey)?.tenantId
            val headerTenant = call.request.header("X-Tenant-Id")?.takeIf { it.isNotBlank() }
            if (principalTenant != null && headerTenant != null && headerTenant != principalTenant) {
                throw SecurityException("X-Tenant-Id header '$headerTenant' does not match authenticated tenant")
            }
            val tenantId = principalTenant ?: headerTenant ?: "default"
            if (tenantRateLimiter != null && !tenantRateLimiter.tryAcquire(tenantId)) {
                call.response.header(HttpHeaders.RetryAfter, "1")
                call.respond(
                    HttpStatusCode.TooManyRequests,
                    mapOf("error" to "RATE_LIMIT_EXCEEDED", "message" to "Rate limit exceeded for tenant '$tenantId'")
                )
                return@post
            }
            val traceId = call.request.header("X-Trace-Id")?.takeIf { it.isNotBlank() }
                ?: call.request.header("traceparent")?.takeIf { it.isNotBlank() }
                ?: UUID.randomUUID().toString()

            val rawBody = call.receiveText()
            val payload = if (rawBody.isBlank()) {
                JsonObject(emptyMap())
            } else {
                json.decodeFromString(JsonObject.serializer(), rawBody)
            }

            val result = startWorkflowUseCase.execute(
                workflowName = workflowName,
                idempotencyKey = idempotencyKey,
                correlationId = correlationId,
                initialPayload = payload,
                traceId = traceId,
                tenantId = tenantId
            )

            val httpStatus = when {
                result.isIdempotentReplay -> HttpStatusCode.OK
                result.execution.status == ExecutionStatus.WAITING_ASYNC -> HttpStatusCode.Accepted
                else -> HttpStatusCode.OK
            }
            call.respond(httpStatus, result.execution.toSnapshotResponse())
        }

        post("/resume/{correlationId}") {
            val correlationId = call.parameters["correlationId"]
                ?: throw IllegalArgumentException("Missing correlationId path parameter")

            val idempotencyKey = call.request.header("Idempotency-Key")?.takeIf { it.isNotBlank() }
            val principalTenant = call.attributes.getOrNull(AuthPrincipalKey)?.tenantId
            val headerTenant = call.request.header("X-Tenant-Id")?.takeIf { it.isNotBlank() }
            if (principalTenant != null && headerTenant != null && headerTenant != principalTenant) {
                throw SecurityException("X-Tenant-Id header '$headerTenant' does not match authenticated tenant")
            }
            val tenantId = principalTenant ?: headerTenant ?: "default"
            if (tenantRateLimiter != null && !tenantRateLimiter.tryAcquire(tenantId)) {
                call.response.header(HttpHeaders.RetryAfter, "1")
                call.respond(
                    HttpStatusCode.TooManyRequests,
                    mapOf("error" to "RATE_LIMIT_EXCEEDED", "message" to "Rate limit exceeded for tenant '$tenantId'")
                )
                return@post
            }
            val request = call.receive<ResumeRequest>()
            val updated = resumeAsyncWorkflowUseCase.execute(
                correlationId = correlationId,
                event = request.event,
                data = request.data,
                idempotencyKey = idempotencyKey,
                tenantId = tenantId
            )
            call.respond(HttpStatusCode.OK, updated.toSnapshotResponse())
        }
    }
}
