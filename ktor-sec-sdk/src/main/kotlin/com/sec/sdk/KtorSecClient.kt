package com.sec.sdk

import com.sec.contracts.ErrorResponse
import com.sec.contracts.ExecutionDetailsResponse
import com.sec.contracts.ExecutionSnapshotResponse
import com.sec.contracts.ForceCompensateRequest
import com.sec.contracts.ResumeRequest
import com.sec.contracts.WorkflowSummaryResponse
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.header
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import io.ktor.serialization.kotlinx.json.json
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import java.util.UUID

class KtorSecApiException(
    val statusCode: Int,
    val errorCode: String,
    override val message: String
) : RuntimeException("[$statusCode] $errorCode: $message")

@Serializable
data class TenantDto(
    val id: String,
    val name: String,
    val status: String,
    val metadata: JsonObject = JsonObject(emptyMap()),
    @SerialName("created_at") val createdAt: String,
    @SerialName("updated_at") val updatedAt: String
)

@Serializable
data class CreateTenantDto(
    val id: String,
    val name: String,
    val metadata: JsonObject = JsonObject(emptyMap())
)

@Serializable
data class UpdateTenantStatusDto(
    val status: String
)

/**
 * Lightweight Kotlin Client SDK for ktor-sec.
 */
class KtorSecClient(
    private val baseUrl: String,
    private val tenantId: String = "default",
    private val bearerToken: String? = null,
    private val httpClient: HttpClient = defaultClient()
) {
    private val base = baseUrl.trimEnd('/')
    private val errorJson = Json { ignoreUnknownKeys = true }

    suspend fun startExecution(
        workflowName: String,
        payload: JsonObject,
        idempotencyKey: String = UUID.randomUUID().toString(),
        correlationId: String = UUID.randomUUID().toString(),
        traceId: String? = null
    ): ExecutionSnapshotResponse {
        val resp = httpClient.request("$base/v1/workflows/$workflowName/executions") {
            method = HttpMethod.Post
            contentType(ContentType.Application.Json)
            header("Idempotency-Key", idempotencyKey)
            header("X-Correlation-Id", correlationId)
            header("X-Tenant-Id", tenantId)
            if (!traceId.isNullOrBlank()) header("X-Trace-Id", traceId)
            if (!bearerToken.isNullOrBlank()) header("Authorization", "Bearer $bearerToken")
            setBody(payload)
        }
        return decodeOrThrow(resp)
    }

    suspend fun resumeExecution(
        correlationId: String,
        event: String,
        data: JsonObject = JsonObject(emptyMap()),
        idempotencyKey: String = UUID.randomUUID().toString()
    ): ExecutionSnapshotResponse {
        val resp = httpClient.request("$base/v1/workflows/resume/$correlationId") {
            method = HttpMethod.Post
            contentType(ContentType.Application.Json)
            header("Idempotency-Key", idempotencyKey)
            header("X-Tenant-Id", tenantId)
            if (!bearerToken.isNullOrBlank()) header("Authorization", "Bearer $bearerToken")
            setBody(ResumeRequest(event = event, data = data))
        }
        return decodeOrThrow(resp)
    }

    suspend fun getExecution(executionId: UUID): ExecutionDetailsResponse {
        val resp = httpClient.request("$base/v1/executions/$executionId") {
            method = HttpMethod.Get
            header("X-Tenant-Id", tenantId)
            if (!bearerToken.isNullOrBlank()) header("Authorization", "Bearer $bearerToken")
        }
        return decodeOrThrow(resp)
    }

    suspend fun listWorkflows(): List<WorkflowSummaryResponse> {
        val resp = httpClient.request("$base/v1/workflows") {
            method = HttpMethod.Get
            if (!bearerToken.isNullOrBlank()) header("Authorization", "Bearer $bearerToken")
        }
        return decodeOrThrow(resp)
    }

    suspend fun forceCompensate(
        executionId: UUID,
        reason: String = "Manual compensation"
    ): ExecutionSnapshotResponse {
        val resp = httpClient.request("$base/v1/admin/executions/$executionId/compensate") {
            method = HttpMethod.Post
            contentType(ContentType.Application.Json)
            if (!bearerToken.isNullOrBlank()) header("Authorization", "Bearer $bearerToken")
            setBody(ForceCompensateRequest(reason = reason))
        }
        return decodeOrThrow(resp)
    }

    suspend fun retryExecution(executionId: UUID): ExecutionSnapshotResponse {
        val resp = httpClient.request("$base/v1/admin/executions/$executionId/retry") {
            method = HttpMethod.Post
            if (!bearerToken.isNullOrBlank()) header("Authorization", "Bearer $bearerToken")
        }
        return decodeOrThrow(resp)
    }

    suspend fun listTenants(): List<TenantDto> {
        val resp = httpClient.request("$base/v1/admin/tenants") {
            method = HttpMethod.Get
            if (!bearerToken.isNullOrBlank()) header("Authorization", "Bearer $bearerToken")
        }
        return decodeOrThrow(resp)
    }

    suspend fun createTenant(
        id: String,
        name: String,
        metadata: JsonObject = JsonObject(emptyMap())
    ): TenantDto {
        val resp = httpClient.request("$base/v1/admin/tenants") {
            method = HttpMethod.Post
            contentType(ContentType.Application.Json)
            if (!bearerToken.isNullOrBlank()) header("Authorization", "Bearer $bearerToken")
            setBody(CreateTenantDto(id = id, name = name, metadata = metadata))
        }
        return decodeOrThrow(resp)
    }

    suspend fun updateTenantStatus(tenantId: String, status: String): TenantDto {
        val resp = httpClient.request("$base/v1/admin/tenants/$tenantId/status") {
            method = HttpMethod.Patch
            contentType(ContentType.Application.Json)
            if (!bearerToken.isNullOrBlank()) header("Authorization", "Bearer $bearerToken")
            setBody(UpdateTenantStatusDto(status = status))
        }
        return decodeOrThrow(resp)
    }

    private suspend inline fun <reified T> decodeOrThrow(response: HttpResponse): T {
        if (!response.status.isSuccess()) {
            val raw = runCatching { response.bodyAsText() }.getOrDefault("")
            val err = runCatching { errorJson.decodeFromString(ErrorResponse.serializer(), raw) }.getOrNull()
            throw KtorSecApiException(
                statusCode = response.status.value,
                errorCode = err?.error ?: "HTTP_${response.status.value}",
                message = err?.message ?: raw.ifBlank { response.status.description }
            )
        }
        return response.body()
    }

    companion object {
        fun defaultClient(): HttpClient = HttpClient(CIO) {
            install(ContentNegotiation) {
                json(Json { ignoreUnknownKeys = true })
            }
        }
    }
}
