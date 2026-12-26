package com.sec.interfaces.rest

import com.sec.application.usecase.TenantUseCase
import com.sec.domain.model.Tenant
import com.sec.domain.model.TenantStatus
import com.sec.infrastructure.security.AuthPrincipalKey
import io.ktor.http.HttpStatusCode
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.patch
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

@Serializable
data class CreateTenantRequest(
    val id: String,
    val name: String,
    val metadata: JsonObject = JsonObject(emptyMap())
)

@Serializable
data class UpdateTenantStatusRequest(
    val status: String
)

@Serializable
data class TenantResponse(
    val id: String,
    val name: String,
    val status: String,
    val metadata: JsonObject,
    @SerialName("created_at") val createdAt: String,
    @SerialName("updated_at") val updatedAt: String
)

fun Tenant.toResponse(): TenantResponse = TenantResponse(
    id = id,
    name = name,
    status = status.name,
    metadata = metadata,
    createdAt = createdAt.toString(),
    updatedAt = updatedAt.toString()
)

fun Route.tenantRoutes(tenantUseCase: TenantUseCase) {
    route("/v1/admin/tenants") {
        get {
            val principal = call.attributes.getOrNull(AuthPrincipalKey)
            val list = if (principal != null && principal.tenantId != "default") {
                listOf(tenantUseCase.getTenant(principal.tenantId).toResponse())
            } else {
                tenantUseCase.listTenants().map { it.toResponse() }
            }
            call.respond(HttpStatusCode.OK, list)
        }

        post {
            val principal = call.attributes.getOrNull(AuthPrincipalKey)
            if (principal != null && principal.tenantId != "default") {
                throw SecurityException("Only platform admin ('default') can register new tenants")
            }
            val req = call.receive<CreateTenantRequest>()
            val created = tenantUseCase.createTenant(req.id, req.name, req.metadata)
            call.respond(HttpStatusCode.Created, created.toResponse())
        }

        get("/{tenantId}") {
            val tenantId = call.parameters["tenantId"]
                ?: throw IllegalArgumentException("Missing tenantId path parameter")
            val principal = call.attributes.getOrNull(AuthPrincipalKey)
            if (principal != null && principal.tenantId != "default" && tenantId != principal.tenantId) {
                throw SecurityException("Cross-tenant access denied for tenant '$tenantId'")
            }
            val tenant = tenantUseCase.getTenant(tenantId)
            call.respond(HttpStatusCode.OK, tenant.toResponse())
        }

        patch("/{tenantId}/status") {
            val tenantId = call.parameters["tenantId"]
                ?: throw IllegalArgumentException("Missing tenantId path parameter")
            val principal = call.attributes.getOrNull(AuthPrincipalKey)
            if (principal != null && principal.tenantId != "default" && tenantId != principal.tenantId) {
                throw SecurityException("Cross-tenant mutation denied for tenant '$tenantId'")
            }
            val req = call.receive<UpdateTenantStatusRequest>()
            val status = runCatching { TenantStatus.valueOf(req.status.uppercase()) }.getOrElse {
                throw IllegalArgumentException("Invalid tenant status '${req.status}'. Allowed: ACTIVE, SUSPENDED")
            }
            val updated = tenantUseCase.updateStatus(tenantId, status)
            call.respond(HttpStatusCode.OK, updated.toResponse())
        }
    }
}
