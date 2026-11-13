package com.sec.infrastructure.security

import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCallPipeline
import io.ktor.server.application.call
import io.ktor.server.request.header
import io.ktor.server.request.path
import io.ktor.server.response.respond
import io.ktor.util.AttributeKey
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.security.MessageDigest
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

enum class SecRole {
    SEC_VIEWER,
    SEC_EXECUTOR,
    SEC_ADMIN
}

data class AuthPrincipal(
    val subject: String,
    val tenantId: String,
    val roles: Set<SecRole>
)

data class AuthConfig(
    val enabled: Boolean = System.getenv("AUTH_ENABLED")?.toBooleanStrictOrNull() ?: false,
    val jwtSecret: String = System.getenv("JWT_SECRET") ?: DEFAULT_DEV_SECRET,
    val issuer: String? = System.getenv("JWT_ISSUER")?.takeIf { it.isNotBlank() }
) {
    companion object {
        const val DEFAULT_DEV_SECRET = "dev-secret-change-in-production-32bytes!"
    }
}

object JwtVerifier {
    private val json = Json { ignoreUnknownKeys = true }
    private val urlDecoder = Base64.getUrlDecoder()

    fun verify(token: String, secret: String, expectedIssuer: String? = null): AuthPrincipal? {
        val parts = token.split(".")
        if (parts.size != 3) return null

        val headerJson = runCatching {
            String(urlDecoder.decode(parts[0]), Charsets.UTF_8)
        }.getOrNull() ?: return null
        val headerObj = runCatching {
            json.decodeFromString(JsonObject.serializer(), headerJson)
        }.getOrNull() ?: return null
        val alg = headerObj["alg"]?.jsonPrimitive?.content
        if (alg != "HS256") return null

        val signingInput = "${parts[0]}.${parts[1]}"
        val expectedSig = hmacSha256(signingInput.toByteArray(Charsets.UTF_8), secret.toByteArray(Charsets.UTF_8))
        val actualSig = runCatching { urlDecoder.decode(parts[2]) }.getOrNull() ?: return null
        if (!MessageDigest.isEqual(expectedSig, actualSig)) return null

        val payloadJson = runCatching {
            String(urlDecoder.decode(parts[1]), Charsets.UTF_8)
        }.getOrNull() ?: return null

        val claims = runCatching {
            json.decodeFromString(JsonObject.serializer(), payloadJson)
        }.getOrNull() ?: return null

        // Enforce mandatory exp claim
        val exp = claims["exp"]?.jsonPrimitive?.content?.toLongOrNull() ?: return null
        if (exp < (System.currentTimeMillis() / 1000L)) {
            return null
        }

        if (expectedIssuer != null) {
            val iss = claims["iss"]?.jsonPrimitive?.content
            if (iss != expectedIssuer) return null
        }

        val sub = claims["sub"]?.jsonPrimitive?.content ?: "anonymous"
        val tenantId = claims["tenant_id"]?.jsonPrimitive?.content ?: "default"
        val rolesArray = claims["roles"] as? JsonArray
        val roles = rolesArray?.mapNotNull { el ->
            runCatching { SecRole.valueOf(el.jsonPrimitive.content.uppercase()) }.getOrNull()
        }?.toSet() ?: emptySet()

        return AuthPrincipal(subject = sub, tenantId = tenantId, roles = roles)
    }

    fun signForTest(
        subject: String,
        tenantId: String,
        roles: Set<SecRole>,
        secret: String,
        issuer: String? = null,
        expiresInSeconds: Long = 3600,
        algorithm: String = "HS256",
        includeExp: Boolean = true
    ): String {
        val encoder = Base64.getUrlEncoder().withoutPadding()
        val header = encoder.encodeToString("""{"alg":"$algorithm","typ":"JWT"}""".toByteArray(Charsets.UTF_8))
        val exp = (System.currentTimeMillis() / 1000L) + expiresInSeconds
        val rolesJson = roles.joinToString(",") { "\"${it.name}\"" }
        val issPart = if (issuer != null) """"iss":"$issuer",""" else ""
        val expPart = if (includeExp) ""","exp":$exp""" else ""
        val payload = """{${issPart}"sub":"$subject","tenant_id":"$tenantId","roles":[$rolesJson]$expPart}"""
        val encodedPayload = encoder.encodeToString(payload.toByteArray(Charsets.UTF_8))
        val signingInput = "$header.$encodedPayload"
        val sig = encoder.encodeToString(hmacSha256(signingInput.toByteArray(Charsets.UTF_8), secret.toByteArray(Charsets.UTF_8)))
        return "$signingInput.$sig"
    }

    private fun hmacSha256(data: ByteArray, secret: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(secret, "HmacSHA256"))
        return mac.doFinal(data)
    }
}

val AuthPrincipalKey = AttributeKey<AuthPrincipal>("AuthPrincipal")

fun Application.configureJwtAuth(authConfig: AuthConfig) {
    if (!authConfig.enabled) return

    require(authConfig.jwtSecret != AuthConfig.DEFAULT_DEV_SECRET && authConfig.jwtSecret.length >= 32) {
        "When AUTH_ENABLED=true, a non-default JWT_SECRET with at least 32 characters must be configured"
    }

    intercept(ApplicationCallPipeline.Plugins) {
        val path = call.request.path()
        if (!path.startsWith("/v1/")) {
            return@intercept
        }

        val authHeader = call.request.header("Authorization")
        val token = authHeader?.removePrefix("Bearer ")?.trim()?.takeIf {
            authHeader.startsWith("Bearer ", ignoreCase = true) && it.isNotEmpty()
        }

        if (token == null) {
            call.respond(HttpStatusCode.Unauthorized, mapOf("error" to "UNAUTHORIZED", "message" to "Missing Bearer token"))
            finish()
            return@intercept
        }

        val principal = JwtVerifier.verify(token, authConfig.jwtSecret, authConfig.issuer)
        if (principal == null) {
            call.respond(HttpStatusCode.Unauthorized, mapOf("error" to "UNAUTHORIZED", "message" to "Invalid or expired token"))
            finish()
            return@intercept
        }

        val allowed = when {
            path.startsWith("/v1/admin") -> SecRole.SEC_ADMIN in principal.roles
            call.request.local.method.value == "POST" ->
                SecRole.SEC_EXECUTOR in principal.roles || SecRole.SEC_ADMIN in principal.roles
            else ->
                SecRole.SEC_VIEWER in principal.roles ||
                    SecRole.SEC_EXECUTOR in principal.roles ||
                    SecRole.SEC_ADMIN in principal.roles
        }

        if (!allowed) {
            call.respond(HttpStatusCode.Forbidden, mapOf("error" to "FORBIDDEN", "message" to "Insufficient role for $path"))
            finish()
            return@intercept
        }

        call.attributes.put(AuthPrincipalKey, principal)
    }
}
