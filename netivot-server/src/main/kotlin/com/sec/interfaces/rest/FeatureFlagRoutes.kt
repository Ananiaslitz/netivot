package com.sec.interfaces.rest

import com.sec.application.usecase.FeatureFlagUseCase
import com.sec.domain.model.FeatureFlag
import com.sec.domain.model.FlagEvaluationResult
import com.sec.domain.model.FlagRule
import com.sec.domain.model.FlagVariant
import com.sec.domain.model.WorkflowRollout
import com.sec.infrastructure.security.AuthPrincipalKey
import io.ktor.http.HttpStatusCode
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.util.UUID

@Serializable
data class UpsertFlagRequest(
    @SerialName("tenant_id") val tenantId: String = "*",
    val enabled: Boolean = true,
    val value: JsonElement = JsonPrimitive(true),
    val description: String = "",
    @SerialName("rollout_percentage") val rolloutPercentage: Int = 100,
    val salt: String = "",
    @SerialName("stickiness_key") val stickinessKey: String = "correlation_id",
    val variants: List<FlagVariant> = emptyList(),
    val rules: List<FlagRule> = emptyList()
)

@Serializable
data class FeatureFlagResponse(
    val key: String,
    @SerialName("tenant_id") val tenantId: String,
    val enabled: Boolean,
    val value: JsonElement,
    val description: String,
    @SerialName("rollout_percentage") val rolloutPercentage: Int,
    val salt: String,
    @SerialName("stickiness_key") val stickinessKey: String,
    val variants: List<FlagVariant>,
    val rules: List<FlagRule>,
    @SerialName("updated_at") val updatedAt: String
)

@Serializable
data class EvaluateFlagRequest(
    @SerialName("tenant_id") val tenantId: String = "default",
    @SerialName("correlation_id") val correlationId: String = UUID.randomUUID().toString(),
    val payload: JsonObject = JsonObject(emptyMap())
)

@Serializable
data class EvaluateFlagResponse(
    val key: String,
    val value: JsonElement,
    val reason: String,
    val bucket: Int? = null,
    val variant: String? = null
)

@Serializable
data class UpsertRolloutRequest(
    @SerialName("tenant_id") val tenantId: String = "*",
    @SerialName("target_version") val targetVersion: String,
    @SerialName("baseline_version") val baselineVersion: String? = null,
    val percentage: Int,
    val enabled: Boolean = true
)

@Serializable
data class WorkflowRolloutResponse(
    @SerialName("workflow_name") val workflowName: String,
    @SerialName("tenant_id") val tenantId: String,
    @SerialName("target_version") val targetVersion: String,
    @SerialName("baseline_version") val baselineVersion: String? = null,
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
    rolloutPercentage = rolloutPercentage,
    salt = salt,
    stickinessKey = stickinessKey,
    variants = variants,
    rules = rules,
    updatedAt = updatedAt.toString()
)

fun FlagEvaluationResult.toResponse() = EvaluateFlagResponse(
    key = key,
    value = value,
    reason = reason,
    bucket = bucket,
    variant = variant
)

fun WorkflowRollout.toResponse() = WorkflowRolloutResponse(
    workflowName = workflowName,
    tenantId = tenantId,
    targetVersion = targetVersion,
    baselineVersion = baselineVersion,
    percentage = percentage,
    enabled = enabled,
    updatedAt = updatedAt.toString()
)

fun Route.featureFlagRoutes(featureFlagUseCase: FeatureFlagUseCase) {
    fun requireTenantScope(principalTenant: String?, targetTenant: String) {
        if (principalTenant != null && principalTenant != "default" && targetTenant != principalTenant) {
            throw SecurityException("Cross-tenant operation denied: principal tenant '$principalTenant' cannot target '$targetTenant'")
        }
    }

    route("/v1/admin") {
        route("/flags") {
            get {
                val principalTenant = call.attributes.getOrNull(AuthPrincipalKey)?.tenantId
                val flags = featureFlagUseCase.listFlags()
                    .filter { principalTenant == null || principalTenant == "default" || it.tenantId == principalTenant || it.tenantId == "*" }
                    .map { it.toResponse() }
                call.respond(HttpStatusCode.OK, flags)
            }

            put("/{flagKey}") {
                val flagKey = call.parameters["flagKey"]
                    ?: throw IllegalArgumentException("Missing flagKey path parameter")
                val req = call.receive<UpsertFlagRequest>()
                requireTenantScope(call.attributes.getOrNull(AuthPrincipalKey)?.tenantId, req.tenantId)
                val saved = featureFlagUseCase.upsertFlag(
                    key = flagKey,
                    tenantId = req.tenantId,
                    enabled = req.enabled,
                    value = req.value,
                    description = req.description,
                    rolloutPercentage = req.rolloutPercentage,
                    salt = req.salt,
                    stickinessKey = req.stickinessKey,
                    variants = req.variants,
                    rules = req.rules
                )
                call.respond(HttpStatusCode.OK, saved.toResponse())
            }

            post("/{flagKey}/evaluate") {
                val flagKey = call.parameters["flagKey"]
                    ?: throw IllegalArgumentException("Missing flagKey path parameter")
                val req = call.receive<EvaluateFlagRequest>()
                requireTenantScope(call.attributes.getOrNull(AuthPrincipalKey)?.tenantId, req.tenantId)
                val result = featureFlagUseCase.evaluateFlag(
                    key = flagKey,
                    tenantId = req.tenantId,
                    correlationId = req.correlationId,
                    payload = req.payload
                )
                call.respond(HttpStatusCode.OK, result.toResponse())
            }

            delete("/{flagKey}") {
                val flagKey = call.parameters["flagKey"]
                    ?: throw IllegalArgumentException("Missing flagKey path parameter")
                val tenantId = call.request.queryParameters["tenant"] ?: "*"
                requireTenantScope(call.attributes.getOrNull(AuthPrincipalKey)?.tenantId, tenantId)
                val deleted = featureFlagUseCase.deleteFlag(flagKey, tenantId)
                call.respond(HttpStatusCode.OK, mapOf("deleted" to deleted))
            }
        }

        route("/rollouts") {
            get {
                val principalTenant = call.attributes.getOrNull(AuthPrincipalKey)?.tenantId
                val rollouts = featureFlagUseCase.listRollouts()
                    .filter { principalTenant == null || principalTenant == "default" || it.tenantId == principalTenant || it.tenantId == "*" }
                    .map { it.toResponse() }
                call.respond(HttpStatusCode.OK, rollouts)
            }

            put("/{workflowName}") {
                val workflowName = call.parameters["workflowName"]
                    ?: throw IllegalArgumentException("Missing workflowName path parameter")
                val req = call.receive<UpsertRolloutRequest>()
                requireTenantScope(call.attributes.getOrNull(AuthPrincipalKey)?.tenantId, req.tenantId)
                val saved = featureFlagUseCase.upsertRollout(
                    workflowName = workflowName,
                    tenantId = req.tenantId,
                    targetVersion = req.targetVersion,
                    percentage = req.percentage,
                    enabled = req.enabled,
                    baselineVersion = req.baselineVersion
                )
                call.respond(HttpStatusCode.OK, saved.toResponse())
            }

            delete("/{workflowName}") {
                val workflowName = call.parameters["workflowName"]
                    ?: throw IllegalArgumentException("Missing workflowName path parameter")
                val tenantId = call.request.queryParameters["tenant"] ?: "*"
                requireTenantScope(call.attributes.getOrNull(AuthPrincipalKey)?.tenantId, tenantId)
                val deleted = featureFlagUseCase.deleteRollout(workflowName, tenantId)
                call.respond(HttpStatusCode.OK, mapOf("deleted" to deleted))
            }
        }
    }
}
