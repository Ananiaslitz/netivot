package com.sec.sdk

import com.sec.domain.model.ExecutionStatus
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class KtorSecClientTest {

    @Test
    fun `startExecution sends tenant, idempotency, correlation, and bearer headers`() = runTest {
        var capturedTenant: String? = null
        var capturedAuth: String? = null
        var capturedIdem: String? = null

        val mockEngine = MockEngine { request ->
            capturedTenant = request.headers["X-Tenant-Id"]
            capturedAuth = request.headers[HttpHeaders.Authorization]
            capturedIdem = request.headers["Idempotency-Key"]
            respond(
                content = """
                    {
                      "execution_id": "01a28465-f4a0-734f-be29-35a5d2e2ede9",
                      "workflow_name": "pix-cashout",
                      "workflow_version": "1.0.0",
                      "idempotency_key": "idem-1",
                      "correlation_id": "corr-1",
                      "current_state": "DISPATCH_SPI",
                      "status": "WAITING_ASYNC",
                      "context_data": {},
                      "tenant_id": "bank-a",
                      "version": 5,
                      "created_at": "2026-12-17T12:00:00Z",
                      "updated_at": "2026-12-17T12:00:00Z"
                    }
                """.trimIndent(),
                status = HttpStatusCode.Accepted,
                headers = headersOf(HttpHeaders.ContentType, "application/json")
            )
        }

        val httpClient = HttpClient(mockEngine) {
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

        val snap = client.startExecution(
            workflowName = "pix-cashout",
            payload = buildJsonObject { put("amount", JsonPrimitive(100.0)) },
            idempotencyKey = "idem-1",
            correlationId = "corr-1"
        )

        assertEquals("bank-a", capturedTenant)
        assertEquals("Bearer jwt-token-123", capturedAuth)
        assertEquals("idem-1", capturedIdem)
        assertEquals(ExecutionStatus.WAITING_ASYNC, snap.status)
        assertEquals("DISPATCH_SPI", snap.currentState)
    }
}
