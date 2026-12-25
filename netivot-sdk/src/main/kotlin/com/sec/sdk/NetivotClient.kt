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
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.ResponseException
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.header
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.http.contentType
import io.ktor.http.encodeURLPathPart
import io.ktor.http.isSuccess
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import java.io.Closeable
import java.io.IOException
import java.util.UUID
import kotlin.math.min
import kotlin.random.Random

class NetivotApiException(
    val statusCode: Int,
    val errorCode: String,
    override val message: String
) : RuntimeException("[$statusCode] $errorCode: $message") {
    fun isConflict(): Boolean = statusCode == 409
    fun isRetryable(): Boolean = statusCode == 429 || statusCode == 502 || statusCode == 503 || statusCode == 504 ||
        (statusCode == 409 && errorCode == "OPTIMISTIC_LOCK_CONFLICT")
}

data class RetryPolicy(
    val maxAttempts: Int = 3,
    val baseDelayMs: Long = 100L,
    val maxDelayMs: Long = 2_000L
) {
    init {
        require(maxAttempts >= 1) { "maxAttempts must be >= 1" }
        require(baseDelayMs >= 0) { "baseDelayMs must be >= 0" }
        require(maxDelayMs >= baseDelayMs) { "maxDelayMs must be >= baseDelayMs" }
    }
}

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
 * Production-grade Kotlin Client SDK for Netivot.
 */
class NetivotClient private constructor(
    private val baseUrl: String,
    private val tenantId: String,
    private val bearerToken: String?,
    private val httpClient: HttpClient,
    private val ownsHttpClient: Boolean,
    private val retryPolicy: RetryPolicy
) : Closeable {

    constructor(
        baseUrl: String,
        tenantId: String = "default",
        bearerToken: String? = null,
        httpClient: HttpClient? = null,
        retryPolicy: RetryPolicy = RetryPolicy(maxAttempts = 1)
    ) : this(
        baseUrl = requireNonBlank(baseUrl, "baseUrl").trimEnd('/'),
        tenantId = requireNonBlank(tenantId, "tenantId"),
        bearerToken = bearerToken,
        httpClient = httpClient ?: defaultClient(),
        ownsHttpClient = httpClient == null,
        retryPolicy = retryPolicy
    )

    suspend fun startExecution(
        workflowName: String,
        payload: JsonObject,
        idempotencyKey: String? = null,
        correlationId: String? = null,
        traceId: String? = null,
        traceparent: String? = null,
        tenantId: String? = null
    ): ExecutionSnapshotResponse {
        val safeWorkflow = requireNonBlank(workflowName, "workflowName").encodeURLPathPart()
        val resolvedIdem = idempotencyKey?.takeIf { it.isNotBlank() } ?: UUID.randomUUID().toString()
        val resolvedCorr = correlationId?.takeIf { it.isNotBlank() } ?: UUID.randomUUID().toString()
        val resolvedTenant = tenantId?.takeIf { it.isNotBlank() } ?: this.tenantId

        return executeWithRetry {
            httpClient.request("$baseUrl/v1/workflows/$safeWorkflow/executions") {
                method = HttpMethod.Post
                contentType(ContentType.Application.Json)
                header("Idempotency-Key", resolvedIdem)
                header("X-Correlation-Id", resolvedCorr)
                header("X-Tenant-Id", resolvedTenant)
                if (!traceId.isNullOrBlank()) header("X-Trace-Id", traceId)
                if (!traceparent.isNullOrBlank()) header("traceparent", traceparent)
                if (!bearerToken.isNullOrBlank()) header("Authorization", "Bearer $bearerToken")
                setBody(payload)
            }
        }
    }

    suspend fun resumeExecution(
        correlationId: String,
        event: String,
        data: JsonObject = JsonObject(emptyMap()),
        idempotencyKey: String? = null,
        traceId: String? = null,
        traceparent: String? = null,
        tenantId: String? = null
    ): ExecutionSnapshotResponse {
        val safeCorr = requireNonBlank(correlationId, "correlationId").encodeURLPathPart()
        val resolvedIdem = idempotencyKey?.takeIf { it.isNotBlank() } ?: UUID.randomUUID().toString()
        val resolvedTenant = tenantId?.takeIf { it.isNotBlank() } ?: this.tenantId

        return executeWithRetry {
            httpClient.request("$baseUrl/v1/workflows/resume/$safeCorr") {
                method = HttpMethod.Post
                contentType(ContentType.Application.Json)
                header("Idempotency-Key", resolvedIdem)
                header("X-Tenant-Id", resolvedTenant)
                if (!traceId.isNullOrBlank()) header("X-Trace-Id", traceId)
                if (!traceparent.isNullOrBlank()) header("traceparent", traceparent)
                if (!bearerToken.isNullOrBlank()) header("Authorization", "Bearer $bearerToken")
                setBody(ResumeRequest(event = event, data = data))
            }
        }
    }

    suspend fun getExecution(
        executionId: UUID,
        tenantId: String? = null,
        traceId: String? = null,
        traceparent: String? = null
    ): ExecutionDetailsResponse {
        val resolvedTenant = tenantId?.takeIf { it.isNotBlank() } ?: this.tenantId
        return executeWithRetry {
            httpClient.request("$baseUrl/v1/executions/$executionId") {
                method = HttpMethod.Get
                header("X-Tenant-Id", resolvedTenant)
                if (!traceId.isNullOrBlank()) header("X-Trace-Id", traceId)
                if (!traceparent.isNullOrBlank()) header("traceparent", traceparent)
                if (!bearerToken.isNullOrBlank()) header("Authorization", "Bearer $bearerToken")
            }
        }
    }

    suspend fun waitForCompletion(
        executionId: UUID,
        timeoutMs: Long = 30_000L,
        initialPollMs: Long = 100L,
        maxPollMs: Long = 1_000L,
        tenantId: String? = null
    ): ExecutionDetailsResponse {
        val deadline = System.currentTimeMillis() + timeoutMs
        var interval = initialPollMs
        while (true) {
            val details = getExecution(executionId, tenantId = tenantId)
            val st = details.execution.status.name
            if (st in TERMINAL_STATUSES) {
                return details
            }
            val remaining = deadline - System.currentTimeMillis()
            if (remaining <= 0) {
                throw NetivotApiException(408, "POLL_TIMEOUT", "Execution '$executionId' did not complete within ${timeoutMs}ms (last status: $st)")
            }
            val jitter = Random.nextLong(0, (interval / 2).coerceAtLeast(1))
            delay(min(remaining, interval + jitter))
            interval = min(maxPollMs, interval * 2)
        }
    }

    suspend fun listWorkflows(): List<WorkflowSummaryResponse> {
        return executeWithRetry {
            httpClient.request("$baseUrl/v1/workflows") {
                method = HttpMethod.Get
                if (!bearerToken.isNullOrBlank()) header("Authorization", "Bearer $bearerToken")
            }
        }
    }

    suspend fun forceCompensate(
        executionId: UUID,
        reason: String = "Manual compensation",
        idempotencyKey: String? = null
    ): ExecutionSnapshotResponse {
        val resolvedIdem = idempotencyKey?.takeIf { it.isNotBlank() } ?: UUID.randomUUID().toString()
        return executeWithRetry {
            httpClient.request("$baseUrl/v1/admin/executions/$executionId/compensate") {
                method = HttpMethod.Post
                contentType(ContentType.Application.Json)
                header("Idempotency-Key", resolvedIdem)
                if (!bearerToken.isNullOrBlank()) header("Authorization", "Bearer $bearerToken")
                setBody(ForceCompensateRequest(reason = reason))
            }
        }
    }

    suspend fun retryExecution(
        executionId: UUID,
        idempotencyKey: String? = null
    ): ExecutionSnapshotResponse {
        val resolvedIdem = idempotencyKey?.takeIf { it.isNotBlank() } ?: UUID.randomUUID().toString()
        return executeWithRetry {
            httpClient.request("$baseUrl/v1/admin/executions/$executionId/retry") {
                method = HttpMethod.Post
                header("Idempotency-Key", resolvedIdem)
                if (!bearerToken.isNullOrBlank()) header("Authorization", "Bearer $bearerToken")
            }
        }
    }

    suspend fun listTenants(): List<TenantDto> {
        return executeWithRetry {
            httpClient.request("$baseUrl/v1/admin/tenants") {
                method = HttpMethod.Get
                if (!bearerToken.isNullOrBlank()) header("Authorization", "Bearer $bearerToken")
            }
        }
    }

    suspend fun createTenant(
        id: String,
        name: String,
        metadata: JsonObject = JsonObject(emptyMap())
    ): TenantDto {
        requireNonBlank(id, "id")
        requireNonBlank(name, "name")
        return executeWithRetry {
            httpClient.request("$baseUrl/v1/admin/tenants") {
                method = HttpMethod.Post
                contentType(ContentType.Application.Json)
                if (!bearerToken.isNullOrBlank()) header("Authorization", "Bearer $bearerToken")
                setBody(CreateTenantDto(id = id, name = name, metadata = metadata))
            }
        }
    }

    suspend fun updateTenantStatus(tenantId: String, status: String): TenantDto {
        val safeTenant = requireNonBlank(tenantId, "tenantId").encodeURLPathPart()
        return executeWithRetry {
            httpClient.request("$baseUrl/v1/admin/tenants/$safeTenant/status") {
                method = HttpMethod.Patch
                contentType(ContentType.Application.Json)
                if (!bearerToken.isNullOrBlank()) header("Authorization", "Bearer $bearerToken")
                setBody(UpdateTenantStatusDto(status = status))
            }
        }
    }

    suspend fun pollTask(
        queueName: String,
        workerId: String,
        leaseMs: Long = 30_000L,
        tenantId: String? = null
    ): JsonObject {
        val effectiveTenant = tenantId?.takeIf { it.isNotBlank() } ?: this.tenantId
        return executeWithRetry {
            httpClient.request("$baseUrl/v1/tasks/poll") {
                method = HttpMethod.Post
                contentType(ContentType.Application.Json)
                header("X-Tenant-Id", effectiveTenant)
                if (!bearerToken.isNullOrBlank()) header("Authorization", "Bearer $bearerToken")
                setBody("""{"queue_name":"$queueName","worker_id":"$workerId","lease_ms":$leaseMs}""")
            }
        }
    }

    suspend fun completeTask(
        taskId: UUID,
        taskToken: UUID,
        result: JsonObject = JsonObject(emptyMap()),
        tenantId: String? = null
    ): ExecutionSnapshotResponse {
        val effectiveTenant = tenantId?.takeIf { it.isNotBlank() } ?: this.tenantId
        return executeWithRetry {
            httpClient.request("$baseUrl/v1/tasks/$taskId/complete") {
                method = HttpMethod.Post
                contentType(ContentType.Application.Json)
                header("X-Tenant-Id", effectiveTenant)
                if (!bearerToken.isNullOrBlank()) header("Authorization", "Bearer $bearerToken")
                setBody("""{"task_token":"$taskToken","result":${Json.encodeToString(JsonObject.serializer(), result)}}""")
            }
        }
    }

    suspend fun sendSignal(
        correlationId: String,
        signalName: String,
        payload: JsonObject = JsonObject(emptyMap()),
        tenantId: String? = null
    ): JsonObject {
        val effectiveTenant = tenantId?.takeIf { it.isNotBlank() } ?: this.tenantId
        return executeWithRetry {
            httpClient.request("$baseUrl/v1/workflows/signals/${correlationId.encodeURLPathPart()}/${signalName.encodeURLPathPart()}") {
                method = HttpMethod.Post
                contentType(ContentType.Application.Json)
                header("X-Tenant-Id", effectiveTenant)
                if (!bearerToken.isNullOrBlank()) header("Authorization", "Bearer $bearerToken")
                setBody(payload)
            }
        }
    }

    suspend fun listHumanTasks(tenantId: String? = null): List<JsonObject> {
        val effectiveTenant = tenantId?.takeIf { it.isNotBlank() } ?: this.tenantId
        return executeWithRetry {
            httpClient.request("$baseUrl/v1/human-tasks") {
                method = HttpMethod.Get
                header("X-Tenant-Id", effectiveTenant)
                if (!bearerToken.isNullOrBlank()) header("Authorization", "Bearer $bearerToken")
            }
        }
    }

    suspend fun completeHumanTask(
        taskId: UUID,
        approved: Boolean,
        formData: JsonObject = JsonObject(emptyMap()),
        tenantId: String? = null
    ): ExecutionSnapshotResponse {
        val effectiveTenant = tenantId?.takeIf { it.isNotBlank() } ?: this.tenantId
        return executeWithRetry {
            httpClient.request("$baseUrl/v1/human-tasks/$taskId/complete") {
                method = HttpMethod.Post
                contentType(ContentType.Application.Json)
                header("X-Tenant-Id", effectiveTenant)
                if (!bearerToken.isNullOrBlank()) header("Authorization", "Bearer $bearerToken")
                setBody("""{"approved":$approved,"form_data":${Json.encodeToString(JsonObject.serializer(), formData)}}""")
            }
        }
    }

    private suspend inline fun <reified T> executeWithRetry(crossinline block: suspend () -> HttpResponse): T {
        var attempt = 0
        while (true) {
            attempt++
            try {
                val resp = block()
                return decodeOrThrow(resp)
            } catch (e: CancellationException) {
                throw e
            } catch (e: ResponseException) {
                val apiErr = toApiException(e.response)
                if (attempt >= retryPolicy.maxAttempts || !apiErr.isRetryable()) throw apiErr
            } catch (e: NetivotApiException) {
                if (attempt >= retryPolicy.maxAttempts || !e.isRetryable()) throw e
            } catch (e: IOException) {
                if (attempt >= retryPolicy.maxAttempts) throw e
            }
            val exp = (retryPolicy.baseDelayMs shl (attempt - 1).coerceAtMost(10)).coerceAtMost(retryPolicy.maxDelayMs)
            val sleepMs = if (exp > 0) Random.nextLong(0, exp + 1) else 0L
            if (sleepMs > 0) delay(sleepMs)
        }
    }

    private suspend inline fun <reified T> decodeOrThrow(response: HttpResponse): T {
        if (!response.status.isSuccess()) {
            throw toApiException(response)
        }
        return response.body()
    }

    private suspend fun toApiException(response: HttpResponse): NetivotApiException {
        val raw = runCatching { response.bodyAsText() }.getOrDefault("")
        val err = runCatching { sharedJson.decodeFromString(ErrorResponse.serializer(), raw) }.getOrNull()
        return NetivotApiException(
            statusCode = response.status.value,
            errorCode = err?.error ?: "HTTP_${response.status.value}",
            message = err?.message ?: raw.ifBlank { response.status.description }
        )
    }

    override fun close() {
        if (ownsHttpClient) {
            httpClient.close()
        }
    }

    companion object {
        private val TERMINAL_STATUSES = setOf("COMPLETED", "FAILED", "COMPENSATED", "COMPENSATION_FAILED")
        internal val sharedJson = Json { ignoreUnknownKeys = true }

        private fun requireNonBlank(value: String, field: String): String {
            if (value.isBlank()) throw IllegalArgumentException("$field must not be blank")
            return value
        }

        fun defaultClient(
            requestTimeoutMs: Long = 15_000L,
            connectTimeoutMs: Long = 5_000L
        ): HttpClient = HttpClient(CIO) {
            install(HttpTimeout) {
                this.requestTimeoutMillis = requestTimeoutMs
                this.connectTimeoutMillis = connectTimeoutMs
            }
            install(ContentNegotiation) {
                json(sharedJson)
            }
        }
    }
}
