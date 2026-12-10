package com.sec.interfaces.rest

import com.sec.application.usecase.FeatureFlagUseCase
import com.sec.domain.model.FeatureFlag
import com.sec.domain.model.WorkflowRollout
import io.ktor.http.HttpStatusCode
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive

@Serializable
data class UpsertFlagRequest(
    @SerialName("tenant_id") val tenantId: String = "*",
    val enabled: Boolean = true,
    val value: JsonElement = JsonPrimitive(true),
    val description: String = ""
)

@Serializable
data class FeatureFlagResponse(
    val key: String,
    @SerialName("tenant_id") val tenantId: String,
    val enabled: Boolean,
    val value: JsonElement,
    val description: String,
    @SerialName("updated_at") val updatedAt: String
)

@Serializable
data class UpsertRolloutRequest(
    @SerialName("tenant_id") val tenantId: String = "*",
    @SerialName("target_version") val targetVersion: String,
    val percentage: Int,
    val enabled: Boolean = true
)

@Serializable
data class WorkflowRolloutResponse(
    @SerialName("workflow_name") val workflowName: String,
    @SerialName("tenant_id") val tenantId: String,
    @SerialName("target_version") val targetVersion: String,
    val percentage: Int,
    val enabled: Boolean,
    @SerialName("updated_at") val updatedAt: String
)

fun FeatureFlag.toResponse() = FeatureFlagResponse(
    key = key,
    tenantId = tenantId,
    enabled = enabled,
    value = value,
    description = description,
    updatedAt = updatedAt.toString()
)

fun WorkflowRollout.toResponse() = WorkflowRolloutResponse(
    workflowName = workflowName,
    tenantId = tenantId,
    targetVersion = targetVersion,
    percentage = percentage,
    enabled = enabled,
    updatedAt = updatedAt.toString()
)

fun Route.featureFlagRoutes(featureFlagUseCase: FeatureFlagUseCase) {
    route("/v1/admin") {
        route("/flags") {
            get {
                call.respond(HttpStatusCode.OK, featureFlagUseCase.listFlags().map { it.toResponse() })
            }

            put("/{flagKey}") {
                val flagKey = call.parameters["flagKey"]
                    ?: throw IllegalArgumentException("Missing flagKey path parameter")
                val req = call.receive<UpsertFlagRequest>()
                val saved = featureFlagUseCase.upsertFlag(
                    key = flagKey,
                    tenantId = req.tenantId,
                    enabled = req.enabled,
                    value = req.value,
                    description = req.description
                )
                call.respond(HttpStatusCode.OK, saved.toResponse())
            }

            delete("/{flagKey}") {
                val flagKey = call.parameters["flagKey"]
                    ?: throw IllegalArgumentException("Missing flagKey path parameter")
                val tenantId = call.request.queryParameters["tenant"] ?: "*"
                val deleted = featureFlagUseCase.deleteFlag(flagKey, tenantId)
                call.respond(HttpStatusCode.OK, mapOf("deleted" to deleted))
            }
        }

        route("/rollouts") {
            get {
                call.respond(HttpStatusCode.OK, featureFlagUseCase.listRollouts().map { it.toResponse() })
            }

            put("/{workflowName}") {
                val workflowName = call.parameters["workflowName"]
                    ?: throw IllegalArgumentException("Missing workflowName path parameter")
                val req = call.receive<UpsertRolloutRequest>()
                val saved = featureFlagUseCase.upsertRollout(
                    workflowName = workflowName,
                    tenantId = req.tenantId,
                    targetVersion = req.targetVersion,
                    percentage = req.percentage,
                    enabled = req.enabled
                )
                call.respond(HttpStatusCode.OK, saved.toResponse())
            }

            delete("/{workflowName}") {
                val workflowName = call.parameters["workflowName"]
                    ?: throw IllegalArgumentException("Missing workflowName path parameter")
                val tenantId = call.request.queryParameters["tenant"] ?: "*"
                val deleted = featureFlagUseCase.deleteRollout(workflowName, tenantId)
                call.respond(HttpStatusCode.OK, mapOf("deleted" to deleted))
            }
        }
    }
}
