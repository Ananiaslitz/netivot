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
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.math.BigInteger
import java.net.HttpURLConnection
import java.net.URI
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.Signature
import java.security.interfaces.RSAPublicKey
import java.security.spec.RSAPublicKeySpec
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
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
    val jwksUrl: String? = System.getenv("OIDC_JWKS_URL")?.takeIf { it.isNotBlank() },
    val issuer: String? = System.getenv("JWT_ISSUER")?.takeIf { it.isNotBlank() },
    val audience: String? = System.getenv("JWT_AUDIENCE")?.takeIf { it.isNotBlank() }
) {
    companion object {
        const val DEFAULT_DEV_SECRET = "dev-secret-change-in-production-32bytes!"
    }
}

class JwksKeyProvider(
    private val jwksUrl: String? = null,
    private val cacheTtlMs: Long = 300_000L,
    private val minRefreshIntervalMs: Long = 10_000L,
    staticKeys: Map<String, RSAPublicKey> = emptyMap()
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val urlDecoder = Base64.getUrlDecoder()
    private val cachedKeys = ConcurrentHashMap<String, RSAPublicKey>(staticKeys)
    private val lastRefreshMs = AtomicLong(0L)

    fun resolveKey(kid: String?): RSAPublicKey? {
        if (kid != null) {
            cachedKeys[kid]?.let {
                if (jwksUrl == null || (System.currentTimeMillis() - lastRefreshMs.get()) < cacheTtlMs) {
                    return it
                }
            }
        }
        if (jwksUrl != null) {
            refreshIfAllowed()
            if (kid != null) return cachedKeys[kid]
            return cachedKeys.values.firstOrNull()
        }
        return if (kid == null) cachedKeys.values.firstOrNull() else null
    }

    @Synchronized
    private fun refreshIfAllowed() {
        val now = System.currentTimeMillis()
        if (now - lastRefreshMs.get() < minRefreshIntervalMs && cachedKeys.isNotEmpty()) return
        val url = jwksUrl ?: return

        runCatching {
            val conn = (URI(url).toURL().openConnection() as HttpURLConnection).apply {
                connectTimeout = 3_000
                readTimeout = 3_000
                requestMethod = "GET"
            }
            conn.inputStream.use { stream ->
                val body = stream.bufferedReader(Charsets.UTF_8).readText()
                val root = json.decodeFromString(JsonObject.serializer(), body)
                val keys = root["keys"]?.jsonArray ?: return@use
                val keyFactory = KeyFactory.getInstance("RSA")
                for (entry in keys) {
                    val obj = entry.jsonObject
                    val kty = obj["kty"]?.jsonPrimitive?.content
                    if (kty != "RSA") continue
                    val kid = obj["kid"]?.jsonPrimitive?.content ?: continue
                    val nB64 = obj["n"]?.jsonPrimitive?.content ?: continue
                    val eB64 = obj["e"]?.jsonPrimitive?.content ?: continue
                    val modulus = BigInteger(1, urlDecoder.decode(nB64))
                    val exponent = BigInteger(1, urlDecoder.decode(eB64))
                    val pubKey = keyFactory.generatePublic(RSAPublicKeySpec(modulus, exponent)) as RSAPublicKey
                    cachedKeys[kid] = pubKey
                }
                lastRefreshMs.set(System.currentTimeMillis())
            }
        }
    }
}

object JwtVerifier {
    private val json = Json { ignoreUnknownKeys = true }
    private val urlDecoder = Base64.getUrlDecoder()

    fun verify(
        token: String,
        secret: String? = null,
        jwksProvider: JwksKeyProvider? = null,
        expectedIssuer: String? = null,
        expectedAudience: String? = null
    ): AuthPrincipal? {
        val parts = token.split(".")
        if (parts.size != 3) return null

        val headerJson = runCatching {
            String(urlDecoder.decode(parts[0]), Charsets.UTF_8)
        }.getOrNull() ?: return null
        val headerObj = runCatching {
            json.decodeFromString(JsonObject.serializer(), headerJson)
        }.getOrNull() ?: return null
        val alg = headerObj["alg"]?.jsonPrimitive?.content ?: return null
        val kid = headerObj["kid"]?.jsonPrimitive?.content

        val signingInput = "${parts[0]}.${parts[1]}"
        val actualSig = runCatching { urlDecoder.decode(parts[2]) }.getOrNull() ?: return null

        val sigValid = when (alg) {
            "HS256" -> {
                val sec = secret ?: return null
                val expectedSig = hmacSha256(signingInput.toByteArray(Charsets.UTF_8), sec.toByteArray(Charsets.UTF_8))
                MessageDigest.isEqual(expectedSig, actualSig)
            }
            "RS256" -> {
                val pubKey = jwksProvider?.resolveKey(kid) ?: return null
                verifyRsaSha256(signingInput.toByteArray(Charsets.UTF_8), actualSig, pubKey)
            }
            else -> false
        }
        if (!sigValid) return null

        val payloadJson = runCatching {
            String(urlDecoder.decode(parts[1]), Charsets.UTF_8)
        }.getOrNull() ?: return null

        val claims = runCatching {
            json.decodeFromString(JsonObject.serializer(), payloadJson)
        }.getOrNull() ?: return null

        val exp = claims["exp"]?.jsonPrimitive?.content?.toLongOrNull() ?: return null
        if (exp < (System.currentTimeMillis() / 1000L)) {
            return null
        }

        if (expectedIssuer != null) {
            val iss = claims["iss"]?.jsonPrimitive?.content
            if (iss != expectedIssuer) return null
        }

        if (expectedAudience != null) {
            val audMatch = when (val audEl = claims["aud"]) {
                is JsonPrimitive -> audEl.content == expectedAudience
                is JsonArray -> audEl.any { (it as? JsonPrimitive)?.content == expectedAudience }
                else -> false
            }
            if (!audMatch) return null
        }

        val sub = claims["sub"]?.jsonPrimitive?.content ?: "anonymous"
        val tenantClaim = claims["tenant_id"]
        val tenantId = if (tenantClaim != null) {
            val rawTenant = runCatching { tenantClaim.jsonPrimitive.content }.getOrNull() ?: return null
            if (rawTenant.isBlank()) return null
            rawTenant
        } else {
            "default"
        }
        val rolesArray = (claims["roles"] as? JsonArray)
            ?: ((claims["realm_access"] as? JsonObject)?.get("roles") as? JsonArray)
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
        audience: String? = null,
        expiresInSeconds: Long = 3600,
        algorithm: String = "HS256",
        includeExp: Boolean = true
    ): String {
        val encoder = Base64.getUrlEncoder().withoutPadding()
        val header = encoder.encodeToString("""{"alg":"$algorithm","typ":"JWT"}""".toByteArray(Charsets.UTF_8))
        val payload = buildPayloadJson(subject, tenantId, roles, issuer, audience, expiresInSeconds, includeExp)
        val encodedPayload = encoder.encodeToString(payload.toByteArray(Charsets.UTF_8))
        val signingInput = "$header.$encodedPayload"
        val sig = encoder.encodeToString(hmacSha256(signingInput.toByteArray(Charsets.UTF_8), secret.toByteArray(Charsets.UTF_8)))
        return "$signingInput.$sig"
    }

    fun signRsaForTest(
        subject: String,
        tenantId: String,
        roles: Set<SecRole>,
        privateKey: PrivateKey,
        kid: String,
        issuer: String? = null,
        audience: String? = null,
        expiresInSeconds: Long = 3600
    ): String {
        val encoder = Base64.getUrlEncoder().withoutPadding()
        val header = encoder.encodeToString("""{"alg":"RS256","typ":"JWT","kid":"$kid"}""".toByteArray(Charsets.UTF_8))
        val payload = buildPayloadJson(subject, tenantId, roles, issuer, audience, expiresInSeconds, includeExp = true)
        val encodedPayload = encoder.encodeToString(payload.toByteArray(Charsets.UTF_8))
        val signingInput = "$header.$encodedPayload"
        val signature = Signature.getInstance("SHA256withRSA").apply {
            initSign(privateKey)
            update(signingInput.toByteArray(Charsets.UTF_8))
        }.sign()
        return "$signingInput.${encoder.encodeToString(signature)}"
    }

    private fun buildPayloadJson(
        subject: String,
        tenantId: String,
        roles: Set<SecRole>,
        issuer: String?,
        audience: String?,
        expiresInSeconds: Long,
        includeExp: Boolean
    ): String {
        val exp = (System.currentTimeMillis() / 1000L) + expiresInSeconds
        val rolesJson = roles.joinToString(",") { "\"${it.name}\"" }
        val issPart = if (issuer != null) """"iss":"$issuer",""" else ""
        val audPart = if (audience != null) """"aud":"$audience",""" else ""
        val expPart = if (includeExp) ""","exp":$exp""" else ""
        return """{${issPart}${audPart}"sub":"$subject","tenant_id":"$tenantId","roles":[$rolesJson]$expPart}"""
    }

    private fun hmacSha256(data: ByteArray, secret: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(secret, "HmacSHA256"))
        return mac.doFinal(data)
    }

    private fun verifyRsaSha256(data: ByteArray, sigBytes: ByteArray, publicKey: RSAPublicKey): Boolean {
        return runCatching {
            Signature.getInstance("SHA256withRSA").run {
                initVerify(publicKey)
                update(data)
                verify(sigBytes)
            }
        }.getOrDefault(false)
    }
}

val AuthPrincipalKey = AttributeKey<AuthPrincipal>("AuthPrincipal")

fun Application.configureJwtAuth(authConfig: AuthConfig) {
    if (!authConfig.enabled) return

    val jwksProvider = authConfig.jwksUrl?.let { JwksKeyProvider(jwksUrl = it) }
    if (jwksProvider == null) {
        require(authConfig.jwtSecret != AuthConfig.DEFAULT_DEV_SECRET && authConfig.jwtSecret.length >= 32) {
            "When AUTH_ENABLED=true without OIDC_JWKS_URL, a non-default JWT_SECRET with at least 32 characters must be configured"
        }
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

        val principal = JwtVerifier.verify(
            token = token,
            secret = if (jwksProvider == null) authConfig.jwtSecret else null,
            jwksProvider = jwksProvider,
            expectedIssuer = authConfig.issuer,
            expectedAudience = authConfig.audience
        )
        if (principal == null) {
            call.respond(HttpStatusCode.Unauthorized, mapOf("error" to "UNAUTHORIZED", "message" to "Invalid or expired token"))
            finish()
            return@intercept
        }

        val allowed = when {
            path == "/v1/auth/me" -> true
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
