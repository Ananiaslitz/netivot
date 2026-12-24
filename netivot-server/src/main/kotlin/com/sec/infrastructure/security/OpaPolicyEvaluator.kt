package com.sec.infrastructure.security

import com.sec.domain.port.PolicyDecision
import com.sec.domain.port.PolicyEvaluatorPort
import com.sec.domain.port.PolicyInput
import com.sec.infrastructure.http.KtorActionDispatcher
import io.ktor.client.HttpClient
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonPrimitive
import org.slf4j.LoggerFactory

@Serializable
private data class OpaQueryRequest(val input: OpaInputPayload)

@Serializable
private data class OpaInputPayload(
    val actor: String,
    val tenant_id: String,
    val action: String,
    val resource: String,
    val roles: List<String>,
    val attributes: Map<String, String>
)

/**
 * Policy-as-Code adapter querying Open Policy Agent (OPA) REST API.
 */
class OpaPolicyEvaluator(
    private val opaUrl: String,
    private val httpClient: HttpClient = KtorActionDispatcher.defaultHttpClient(),
    private val json: Json = Json { ignoreUnknownKeys = true },
    private val timeoutMs: Long = 1_000L,
    private val failOpen: Boolean = false
) : PolicyEvaluatorPort {

    private val logger = LoggerFactory.getLogger(OpaPolicyEvaluator::class.java)
    private val endpoint = "${opaUrl.trimEnd('/')}/v1/data/netivot/authz/allow"

    override suspend fun evaluate(input: PolicyInput): PolicyDecision {
        return try {
            val req = OpaQueryRequest(
                input = OpaInputPayload(
                    actor = input.actor,
                    tenant_id = input.tenantId,
                    action = input.action,
                    resource = input.resource,
                    roles = input.roles.sorted(),
                    attributes = input.attributes
                )
            )
            val response = withTimeout(timeoutMs) {
                httpClient.post(endpoint) {
                    contentType(ContentType.Application.Json)
                    setBody(json.encodeToString(OpaQueryRequest.serializer(), req))
                }
            }
            if (!response.status.isSuccess()) {
                return PolicyDecision(
                    allowed = failOpen,
                    reason = "OPA returned HTTP ${response.status.value}"
                )
            }
            val parsed = json.decodeFromString(JsonObject.serializer(), response.bodyAsText())
            val resultEl: JsonElement? = parsed["result"]
            val allowed = when (resultEl) {
                is JsonPrimitive -> resultEl.booleanOrNull ?: false
                is JsonObject -> resultEl["allow"]?.jsonPrimitive?.booleanOrNull ?: false
                else -> false
            }
            PolicyDecision(allowed = allowed, reason = if (allowed) null else "Denied by OPA policy")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.warn("OPA evaluation failed ({}): {}", endpoint, e.message)
            PolicyDecision(allowed = failOpen, reason = "OPA unreachable: ${e.message}")
        }
    }
}
