package com.sec.sdk

import com.sec.domain.model.ExecutionStatus
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.ClientRequestException
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.util.UUID

class KtorSecClientTest {

    private fun sampleSnapshotJson(status: String = "WAITING_ASYNC", state: String = "DISPATCH_SPI"): String = """
        {
          "execution_id": "01a28465-f4a0-734f-be29-35a5d2e2ede9",
          "workflow_name": "pix-cashout",
          "workflow_version": "1.0.0",
          "idempotency_key": "idem-1",
          "correlation_id": "corr-1",
          "current_state": "$state",
          "status": "$status",
          "context_data": {},
          "tenant_id": "bank-a",
          "version": 5,
          "created_at": "2026-12-17T12:00:00Z",
          "updated_at": "2026-12-17T12:00:00Z"
        }
    """.trimIndent()

    @Test
    fun `startExecution, resumeExecution, and getExecution send expected headers and decode responses`() = runTest {
        val seenPaths = mutableListOf<String>()
        val mockEngine = MockEngine { request ->
            seenPaths.add("${request.method.value} ${request.url.encodedPath}")
            assertEquals("bank-a", request.headers["X-Tenant-Id"])
            assertEquals("Bearer jwt-token-123", request.headers[HttpHeaders.Authorization])

            when {
                request.method == HttpMethod.Post && request.url.encodedPath.endsWith("/executions") -> {
                    assertEquals("idem-1", request.headers["Idempotency-Key"])
                    assertEquals("corr-1", request.headers["X-Correlation-Id"])
                    assertEquals("trace-xyz", request.headers["X-Trace-Id"])
                    respond(sampleSnapshotJson(), HttpStatusCode.Accepted, headersOf(HttpHeaders.ContentType, "application/json"))
                }
                request.method == HttpMethod.Post && request.url.encodedPath.contains("/resume/") -> {
                    assertEquals("res-1", request.headers["Idempotency-Key"])
                    respond(sampleSnapshotJson("COMPLETED", "COMPLETED_END"), HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
                }
                request.method == HttpMethod.Get && request.url.encodedPath.contains("/v1/executions/") -> {
                    respond("""{"execution":${sampleSnapshotJson("COMPLETED", "COMPLETED_END")},"events":[]}""", HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
                }
                else -> respond("Not found", HttpStatusCode.NotFound)
            }
        }

        val httpClient = HttpClient(mockEngine) {
            expectSuccess = true
            install(ContentNegotiation) {
                json(Json { ignoreUnknownKeys = true })
            }
        }

        val client = KtorSecClient(
            baseUrl = "http://ktor-sec.local:8080",
            tenantId = "bank-a",
            bearerToken = "jwt-token-123",
            httpClient = httpClient
        )

        val started = client.startExecution(
            workflowName = "pix-cashout",
            payload = buildJsonObject { put("amount", JsonPrimitive(100.0)) },
            idempotencyKey = "idem-1",
            correlationId = "corr-1",
            traceId = "trace-xyz"
        )
        assertEquals(ExecutionStatus.WAITING_ASYNC, started.status)

        val resumed = client.resumeExecution(
            correlationId = "corr-1",
            event = "SPI_CONFIRMED",
            idempotencyKey = "res-1"
        )
        assertEquals(ExecutionStatus.COMPLETED, resumed.status)

        val details = client.getExecution(UUID.fromString("01a28465-f4a0-734f-be29-35a5d2e2ede9"))
        assertEquals("COMPLETED_END", details.execution.currentState)
        assertEquals(3, seenPaths.size)
    }

    @Test
    fun `client normalizes HTTP 409 into KtorSecApiException even when expectSuccess is enabled`() = runTest {
        val mockEngine = MockEngine {
            respond(
                content = """{"error":"INVALID_EXECUTION_STATE","message":"Already completed"}""",
                status = HttpStatusCode.Conflict,
                headers = headersOf(HttpHeaders.ContentType, "application/json")
            )
        }
        val httpClient = HttpClient(mockEngine) {
            expectSuccess = true
            install(ContentNegotiation) { json(Json { ignoreUnknownKeys = true }) }
        }
        val client = KtorSecClient("http://ktor-sec.local:8080", httpClient = httpClient)

        val ex = assertThrows(KtorSecApiException::class.java) {
            kotlinx.coroutines.runBlocking {
                client.resumeExecution("corr-1", "SPI_CONFIRMED")
            }
        }
        assertEquals(409, ex.statusCode)
        assertEquals("INVALID_EXECUTION_STATE", ex.errorCode)
    }

    @Test
    fun `retryPolicy reuses exact same Idempotency-Key across 503 retries`() = runTest {
        val seenKeys = mutableListOf<String?>()
        var attempt = 0
        val mockEngine = MockEngine { request ->
            attempt++
            seenKeys.add(request.headers["Idempotency-Key"])
            if (attempt == 1) {
                respond("""{"error":"UNAVAILABLE","message":"busy"}""", HttpStatusCode.ServiceUnavailable, headersOf(HttpHeaders.ContentType, "application/json"))
            } else {
                respond(sampleSnapshotJson("COMPLETED", "COMPLETED_END"), HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
            }
        }
        val httpClient = HttpClient(mockEngine) {
            install(ContentNegotiation) { json(Json { ignoreUnknownKeys = true }) }
        }
        val client = KtorSecClient(
            baseUrl = "http://ktor-sec.local:8080",
            httpClient = httpClient,
            retryPolicy = RetryPolicy(maxAttempts = 3, baseDelayMs = 1L, maxDelayMs = 5L)
        )
        val snap = client.startExecution("pix-cashout", buildJsonObject { put("amount", JsonPrimitive(10.0)) })
        assertEquals(ExecutionStatus.COMPLETED, snap.status)
        assertEquals(2, seenKeys.size)
        assertEquals(seenKeys[0], seenKeys[1])
    }
}
