package com.sec.interfaces.rest

import com.sec.contracts.ExecutionDetailsResponse
import com.sec.domain.model.ExecutionNotFoundException
import com.sec.domain.port.ExecutionRepository
import com.sec.infrastructure.security.AuthPrincipalKey
import io.ktor.http.HttpStatusCode
import io.ktor.server.request.header
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.route
import java.util.UUID

fun Route.executionQueryRoutes(
    executionRepository: ExecutionRepository
) {
    route("/v1/executions") {
        get("/{executionId}") {
            val rawId = call.parameters["executionId"]
                ?: throw IllegalArgumentException("Missing executionId path parameter")

            val executionId = runCatching { UUID.fromString(rawId) }.getOrElse {
                throw IllegalArgumentException("Invalid UUID format for executionId: '$rawId'")
            }

            val execution = executionRepository.findById(executionId)
                ?: throw ExecutionNotFoundException("Execution '$executionId' not found")

            val principal = call.attributes.getOrNull(AuthPrincipalKey)
            val headerTenant = call.request.header("X-Tenant-Id")?.takeIf { it.isNotBlank() }
            if (principal != null && headerTenant != null && headerTenant != principal.tenantId) {
                throw SecurityException("Tenant mismatch: token tenant '${principal.tenantId}' does not match X-Tenant-Id '$headerTenant'")
            }
            val requestedTenant = principal?.tenantId ?: headerTenant ?: "default"
            if (execution.tenantId != requestedTenant) {
                throw ExecutionNotFoundException("Execution '$executionId' not found")
            }

            val events = executionRepository.findEvents(executionId)

            call.respond(
                HttpStatusCode.OK,
                ExecutionDetailsResponse(
                    execution = execution.toSnapshotResponse(),
                    events = events.map { it.toResponse() }
                )
            )
        }
    }
}
