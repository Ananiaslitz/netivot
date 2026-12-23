package com.sec.enterprise

import com.sec.domain.model.ActionSpec
import com.sec.domain.port.ActionResult
import com.sec.infrastructure.http.KtorActionDispatcher
import com.sec.infrastructure.http.SsrfGuard
import com.sec.infrastructure.kafka.KafkaSecurityConfig
import com.sec.infrastructure.security.TenantRateLimiter
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.micrometer.prometheusmetrics.PrometheusConfig
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

class HardeningResilienceTest {

    @Test
    fun `Resilience4j CircuitBreaker opens after consecutive 503s and short-circuits further calls`() = runBlocking {
        val httpCalls = AtomicInteger(0)
        val mockClient = HttpClient(MockEngine {
            httpCalls.incrementAndGet()
            respond(
                content = """{"error":"unavailable"}""",
                status = HttpStatusCode.ServiceUnavailable,
                headers = headersOf(HttpHeaders.ContentType, "application/json")
            )
        })

        val registry = PrometheusMeterRegistry(PrometheusConfig.DEFAULT)
        val dispatcher = KtorActionDispatcher(httpClient = mockClient, meterRegistry = registry)
        val action = ActionSpec(method = "POST", url = "http://downstream.local:8080/pay", retries = 0)

        repeat(5) {
            val res = dispatcher.dispatch(action, UUID.randomUUID(), "idem-$it", null, JsonObject(emptyMap()))
            assertTrue(res is ActionResult.Failure)
        }
        assertEquals(5, httpCalls.get())

        // 6th call should be short-circuited by Resilience4j CircuitBreaker without hitting HTTP
        val openRes = dispatcher.dispatch(action, UUID.randomUUID(), "idem-open", null, JsonObject(emptyMap()))
        assertTrue(openRes is ActionResult.Failure)
        assertTrue((openRes as ActionResult.Failure).errorMessage.contains("Circuit breaker OPEN"))
        assertEquals(5, httpCalls.get())
    }

    @Test
    fun `SsrfGuard blocks loopback, cloud metadata, and private IP ranges`() {
        assertThrows<IllegalArgumentException> { SsrfGuard.validateWebhookUrl("http://127.0.0.1:8080/hook") }
        assertThrows<IllegalArgumentException> { SsrfGuard.validateWebhookUrl("http://169.254.169.254/latest/meta-data") }
        assertThrows<IllegalArgumentException> { SsrfGuard.validateWebhookUrl("http://10.0.0.5/internal") }
        assertThrows<IllegalArgumentException> { SsrfGuard.validateWebhookUrl("http://localhost:8080/hook") }
        assertThrows<IllegalArgumentException> { SsrfGuard.validateWebhookUrl("ftp://example.com/file") }

        // Explicitly allowed in local/test mode
        val uri = SsrfGuard.validateWebhookUrl("http://localhost:8080/hook", allowPrivateUrls = true)
        assertEquals("localhost", uri.host)
    }

    @Test
    fun `KafkaSecurityConfig applies SASL_SSL and keystore properties from env`() {
        val env = mapOf(
            "KAFKA_SECURITY_PROTOCOL" to "SASL_SSL",
            "KAFKA_SASL_MECHANISM" to "SCRAM-SHA-512",
            "KAFKA_SASL_JAAS_CONFIG" to "org.apache.kafka.common.security.scram.ScramLoginModule required;",
            "KAFKA_SSL_TRUSTSTORE_LOCATION" to "/etc/kafka/truststore.jks",
            "KAFKA_SSL_TRUSTSTORE_PASSWORD" to "changeit"
        )
        val props = java.util.Properties()
        KafkaSecurityConfig.fromEnv { env[it] }.applyTo(props)
        assertEquals("SASL_SSL", props["security.protocol"])
        assertEquals("SCRAM-SHA-512", props["sasl.mechanism"])
        assertEquals("/etc/kafka/truststore.jks", props["ssl.truststore.location"])
        assertFalse(props.containsKey("ssl.keystore.location"))
    }

    @Test
    fun `TenantRateLimiter enforces per-tenant quota via Resilience4j`() {
        val limiter = TenantRateLimiter(limitForPeriod = 2)
        assertTrue(limiter.tryAcquire("tenant-a"))
        assertTrue(limiter.tryAcquire("tenant-a"))
        assertFalse(limiter.tryAcquire("tenant-a"))
        // Isolated per tenant
        assertTrue(limiter.tryAcquire("tenant-b"))
    }
}
