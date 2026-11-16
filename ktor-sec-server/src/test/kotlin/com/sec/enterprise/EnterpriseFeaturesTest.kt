package com.sec.enterprise

import com.sec.domain.engine.GraphValidator
import com.sec.domain.model.WorkflowValidationException
import com.sec.infrastructure.security.JwksKeyProvider
import com.sec.infrastructure.security.JwtVerifier
import com.sec.infrastructure.security.SecRole
import com.sec.infrastructure.security.SensitiveDataProtector
import com.sec.infrastructure.yaml.YamlWorkflowLoader
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.security.KeyPairGenerator
import java.security.interfaces.RSAPublicKey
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
    fun `SensitiveDataProtector should support zero-downtime key ring rotation across v1 and v2`() {
        val keyV1 = Base64.getEncoder().encodeToString(ByteArray(32) { 1 })
        val keyV2 = Base64.getEncoder().encodeToString(ByteArray(32) { 2 })

        val protectorV1 = SensitiveDataProtector(encryptionKeys = mapOf("v1" to keyV1), activeKeyId = "v1")
        val payload = buildJsonObject { put("pix_key", JsonPrimitive("diego@pix.com")) }
        val encryptedV1 = protectorV1.encryptForStorage(payload)
        assertTrue(encryptedV1["_enc"]!!.jsonPrimitive.content.startsWith("v1:"))

        // Rotate active key to v2 while retaining v1 in keyRing
        val protectorV2 = SensitiveDataProtector(
            encryptionKeys = mapOf("v1" to keyV1, "v2" to keyV2),
            activeKeyId = "v2"
        )
        val encryptedV2 = protectorV2.encryptForStorage(payload)
        assertTrue(encryptedV2["_enc"]!!.jsonPrimitive.content.startsWith("v2:"))

        // Both v1 and v2 payloads must decrypt cleanly
        assertEquals(JsonPrimitive("diego@pix.com"), protectorV2.unprotectFromStorage(encryptedV1.toString())["pix_key"])
        assertEquals(JsonPrimitive("diego@pix.com"), protectorV2.unprotectFromStorage(encryptedV2.toString())["pix_key"])
    }

    @Test
    fun `JwtVerifier should verify RS256 tokens via JwksKeyProvider and enforce audience`() {
        val keyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val pubKey = keyPair.public as RSAPublicKey
        val jwksProvider = JwksKeyProvider(staticKeys = mapOf("kid-2026" to pubKey))

        val token = JwtVerifier.signRsaForTest(
            subject = "oidc-svc",
            tenantId = "unicred-coop-1",
            roles = setOf(SecRole.SEC_EXECUTOR),
            privateKey = keyPair.private,
            kid = "kid-2026",
            issuer = "https://idp.unicred.local",
            audience = "ktor-sec-api"
        )

        val principal = JwtVerifier.verify(
            token = token,
            jwksProvider = jwksProvider,
            expectedIssuer = "https://idp.unicred.local",
            expectedAudience = "ktor-sec-api"
        )
        assertNotNull(principal)
        assertEquals("unicred-coop-1", principal!!.tenantId)
        assertTrue(SecRole.SEC_EXECUTOR in principal.roles)

        // Wrong audience must be rejected
        assertNull(
            JwtVerifier.verify(
                token = token,
                jwksProvider = jwksProvider,
                expectedIssuer = "https://idp.unicred.local",
                expectedAudience = "wrong-aud"
            )
        )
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
