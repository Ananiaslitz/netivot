package com.sec.sdk

import com.sec.contracts.ExecutionDetailsResponse
import com.sec.contracts.ExecutionSnapshotResponse
import com.sec.contracts.ResumeRequest
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.header
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.http.contentType
import io.ktor.serialization.kotlinx.json.json
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import java.util.UUID

/**
 * Lightweight Kotlin Client SDK for ktor-sec.
 */
class KtorSecClient(
    private val baseUrl: String,
    private val tenantId: String = "default",
    private val bearerToken: String? = null,
    private val httpClient: HttpClient = defaultClient()
) {
    suspend fun startExecution(
        workflowName: String,
        payload: JsonObject,
        idempotencyKey: String = UUID.randomUUID().toString(),
        correlationId: String = UUID.randomUUID().toString(),
        traceId: String? = null
    ): ExecutionSnapshotResponse {
        return httpClient.request("${baseUrl.trimEnd('/')}/v1/workflows/$workflowName/executions") {
            method = HttpMethod.Post
            contentType(ContentType.Application.Json)
            header("Idempotency-Key", idempotencyKey)
            header("X-Correlation-Id", correlationId)
            header("X-Tenant-Id", tenantId)
            if (!traceId.isNullOrBlank()) header("X-Trace-Id", traceId)
            if (!bearerToken.isNullOrBlank()) header("Authorization", "Bearer $bearerToken")
            setBody(payload)
        }.body()
    }

    suspend fun resumeExecution(
        correlationId: String,
        event: String,
        data: JsonObject = JsonObject(emptyMap()),
        idempotencyKey: String = UUID.randomUUID().toString()
    ): ExecutionSnapshotResponse {
        return httpClient.request("${baseUrl.trimEnd('/')}/v1/workflows/resume/$correlationId") {
            method = HttpMethod.Post
            contentType(ContentType.Application.Json)
            header("Idempotency-Key", idempotencyKey)
            header("X-Tenant-Id", tenantId)
            if (!bearerToken.isNullOrBlank()) header("Authorization", "Bearer $bearerToken")
            setBody(ResumeRequest(event = event, data = data))
        }.body()
    }

    suspend fun getExecution(executionId: UUID): ExecutionDetailsResponse {
        return httpClient.request("${baseUrl.trimEnd('/')}/v1/executions/$executionId") {
            method = HttpMethod.Get
            header("X-Tenant-Id", tenantId)
            if (!bearerToken.isNullOrBlank()) header("Authorization", "Bearer $bearerToken")
        }.body()
    }

    companion object {
        fun defaultClient(): HttpClient = HttpClient(CIO) {
            install(ContentNegotiation) {
                json(Json { ignoreUnknownKeys = true })
            }
        }
    }
}
