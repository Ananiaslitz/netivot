package com.sec.enterprise

import com.sec.domain.engine.GraphValidator
import com.sec.domain.model.WorkflowValidationException
import com.sec.infrastructure.security.JwtVerifier
import com.sec.infrastructure.security.SecRole
import com.sec.infrastructure.security.SensitiveDataProtector
import com.sec.infrastructure.yaml.YamlWorkflowLoader
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.Base64

class EnterpriseFeaturesTest {

    @Test
    fun `SensitiveDataProtector should mask configured fields and encrypt with AES-256-GCM`() {
        val keyBytes = ByteArray(32) { it.toByte() }
        val keyB64 = Base64.getEncoder().encodeToString(keyBytes)

        val protector = SensitiveDataProtector(
            maskedFields = setOf("cpf", "pix_key"),
            encryptionKeyBase64 = keyB64
        )

        val input = buildJsonObject {
            put("cpf", JsonPrimitive("12345678900"))
            put("amount", JsonPrimitive(100.0))
            put("payer", buildJsonObject {
                put("pix_key", JsonPrimitive("secret@pix.com"))
            })
        }

        val liveEncrypted = protector.encryptForStorage(input)
        assertTrue(liveEncrypted.containsKey("_enc"))
        val liveRestored = protector.unprotectFromStorage(liveEncrypted.toString())
        assertEquals(JsonPrimitive("12345678900"), liveRestored["cpf"])
        assertEquals(JsonPrimitive("secret@pix.com"), liveRestored["payer"]!!.jsonObject["pix_key"])

        val auditProtected = protector.protectAuditPayload(input)
        assertTrue(auditProtected.containsKey("_enc"))
        val auditRestored = protector.unprotectFromStorage(auditProtected.toString())
        assertEquals(JsonPrimitive("***MASKED***"), auditRestored["cpf"])
        assertEquals(JsonPrimitive(100.0), auditRestored["amount"])
        assertEquals(JsonPrimitive("***MASKED***"), auditRestored["payer"]!!.jsonObject["pix_key"])
    }

    @Test
    fun `JwtVerifier should sign, verify, and enforce issuer and expiration`() {
        val secret = "super-secret-jwt-key-for-testing-32bytes"
        val token = JwtVerifier.signForTest(
            subject = "user-123",
            tenantId = "unicred-01",
            roles = setOf(SecRole.SEC_EXECUTOR, SecRole.SEC_ADMIN),
            secret = secret,
            issuer = "ktor-sec"
        )

        val principal = JwtVerifier.verify(token, secret, expectedIssuer = "ktor-sec")
        assertNotNull(principal)
        assertEquals("user-123", principal!!.subject)
        assertEquals("unicred-01", principal.tenantId)
        assertTrue(SecRole.SEC_ADMIN in principal.roles)

        assertNull(JwtVerifier.verify(token, "wrong-secret", expectedIssuer = "ktor-sec"))
        assertNull(JwtVerifier.verify(token, secret, expectedIssuer = "other-issuer"))

        val expiredToken = JwtVerifier.signForTest(
            subject = "user-123",
            tenantId = "unicred-01",
            roles = setOf(SecRole.SEC_VIEWER),
            secret = secret,
            issuer = "ktor-sec",
            expiresInSeconds = -60
        )
        assertNull(JwtVerifier.verify(expiredToken, secret, expectedIssuer = "ktor-sec"))

        val noExpToken = JwtVerifier.signForTest(
            subject = "user-123",
            tenantId = "unicred-01",
            roles = setOf(SecRole.SEC_VIEWER),
            secret = secret,
            issuer = "ktor-sec",
            includeExp = false
        )
        assertNull(JwtVerifier.verify(noExpToken, secret, expectedIssuer = "ktor-sec"))

        val badAlgToken = JwtVerifier.signForTest(
            subject = "user-123",
            tenantId = "unicred-01",
            roles = setOf(SecRole.SEC_VIEWER),
            secret = secret,
            issuer = "ktor-sec",
            algorithm = "none"
        )
        assertNull(JwtVerifier.verify(badAlgToken, secret, expectedIssuer = "ktor-sec"))
    }

    @Test
    fun `YamlWorkflowLoader should validate PARALLEL states and reject empty branches`() {
        val loader = YamlWorkflowLoader(GraphValidator()) { "http://localhost:8081" }

        val validYaml = """
            name: parallel-check
            version: "1.0.0"
            initial_state: FORK_CHECKS
            states:
              FORK_CHECKS:
                type: parallel
                branches:
                  - method: POST
                    url: "http://localhost:8081/fraud"
                  - method: POST
                    url: "http://localhost:8081/balance"
                transitions:
                  - target: DONE
              DONE:
                type: end
                terminal_status: COMPLETED
        """.trimIndent()

        val def = loader.parseAndValidate(validYaml)
        assertEquals(2, def.states["FORK_CHECKS"]!!.branches.size)

        val invalidYaml = """
            name: parallel-empty
            version: "1.0.0"
            initial_state: FORK_CHECKS
            states:
              FORK_CHECKS:
                type: parallel
                branches: []
                transitions:
                  - target: DONE
              DONE:
                type: end
                terminal_status: COMPLETED
        """.trimIndent()

        assertThrows(WorkflowValidationException::class.java) {
            loader.parseAndValidate(invalidYaml)
        }
    }
}
