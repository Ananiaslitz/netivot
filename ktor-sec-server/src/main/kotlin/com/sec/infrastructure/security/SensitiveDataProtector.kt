package com.sec.infrastructure.security

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

class SensitiveDataProtector(
    private val maskedFields: Set<String> = emptySet(),
    encryptionKeyBase64: String? = null,
    private val json: Json = Json { ignoreUnknownKeys = true }
) {
    private val random = SecureRandom()
    private val secretKey: SecretKey? = encryptionKeyBase64?.takeIf { it.isNotBlank() }?.let { b64 ->
        val raw = Base64.getDecoder().decode(b64)
        require(raw.size == 16 || raw.size == 24 || raw.size == 32) {
            "AES key must be 128, 192, or 256 bits (got ${raw.size * 8} bits)"
        }
        SecretKeySpec(raw, "AES")
    }

    val isEncryptionEnabled: Boolean get() = secretKey != null

    fun maskForAudit(obj: JsonObject): JsonObject {
        if (maskedFields.isEmpty()) return obj
        return maskObject(obj)
    }

    /**
     * Encrypts live workflow state (context_data / outbox) WITHOUT destructive masking,
     * preserving sensitive values needed after ASYNC_WAIT or during compensation.
     */
    fun encryptForStorage(obj: JsonObject): JsonObject {
        val key = secretKey ?: return obj
        return encryptObject(obj, key)
    }

    /**
     * Masks configured PII/PCI fields AND encrypts (if enabled) for immutable audit events.
     */
    fun protectAuditPayload(obj: JsonObject): JsonObject {
        val masked = maskForAudit(obj)
        val key = secretKey ?: return masked
        return encryptObject(masked, key)
    }

    fun unprotectFromStorage(rawJson: String): JsonObject {
        val parsed = json.decodeFromString(JsonObject.serializer(), rawJson)
        val encValue = parsed[ENC_FIELD]?.jsonPrimitive?.content ?: return parsed
        if (!encValue.startsWith("v1:")) return parsed
        val key = secretKey
            ?: throw IllegalStateException("Encrypted payload encountered but ENCRYPTION_KEY_BASE64 is not configured")
        val combined = Base64.getDecoder().decode(encValue.removePrefix("v1:"))
        val iv = combined.copyOfRange(0, GCM_IV_BYTES)
        val ciphertext = combined.copyOfRange(GCM_IV_BYTES, combined.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
        val plaintext = cipher.doFinal(ciphertext)
        return json.decodeFromString(JsonObject.serializer(), String(plaintext, Charsets.UTF_8))
    }

    private fun encryptObject(obj: JsonObject, key: SecretKey): JsonObject {
        val plaintext = json.encodeToString(JsonObject.serializer(), obj).toByteArray(Charsets.UTF_8)
        val iv = ByteArray(GCM_IV_BYTES).also { random.nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
        val ciphertext = cipher.doFinal(plaintext)
        val combined = ByteArray(iv.size + ciphertext.size)
        System.arraycopy(iv, 0, combined, 0, iv.size)
        System.arraycopy(ciphertext, 0, combined, iv.size, ciphertext.size)
        val encoded = "v1:" + Base64.getEncoder().encodeToString(combined)
        return buildJsonObject {
            put(ENC_FIELD, JsonPrimitive(encoded))
        }
    }

    private fun maskObject(obj: JsonObject): JsonObject {
        return buildJsonObject {
            obj.forEach { (k, v) ->
                if (maskedFields.any { it.equals(k, ignoreCase = true) }) {
                    put(k, JsonPrimitive("***MASKED***"))
                } else {
                    put(k, maskElement(v))
                }
            }
        }
    }

    private fun maskElement(el: JsonElement): JsonElement = when (el) {
        is JsonObject -> maskObject(el)
        is JsonArray -> JsonArray(el.map { maskElement(it) })
        else -> el
    }

    companion object {
        private const val ENC_FIELD = "_enc"
        private const val GCM_IV_BYTES = 12
        private const val GCM_TAG_BITS = 128

        fun fromEnv(): SensitiveDataProtector {
            val fields = System.getenv("MASK_FIELDS")
                ?.split(",")
                ?.map { it.trim() }
                ?.filter { it.isNotEmpty() }
                ?.toSet()
                ?: emptySet()
            val key = System.getenv("ENCRYPTION_KEY_BASE64")
            return SensitiveDataProtector(maskedFields = fields, encryptionKeyBase64 = key)
        }
    }
}
