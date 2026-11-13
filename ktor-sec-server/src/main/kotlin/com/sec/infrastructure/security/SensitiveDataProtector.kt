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
    encryptionKeys: Map<String, String> = emptyMap(),
    activeKeyId: String? = null,
    private val json: Json = Json { ignoreUnknownKeys = true }
) {
    private val random = SecureRandom()
    private val keyRing: Map<String, SecretKey>
    private val currentKeyId: String?

    init {
        val parsed = linkedMapOf<String, SecretKey>()
        encryptionKeys.forEach { (id, b64) ->
            if (b64.isNotBlank()) parsed[id] = decodeAesKey(b64)
        }
        if (!encryptionKeyBase64.isNullOrBlank() && !parsed.containsKey("v1")) {
            parsed["v1"] = decodeAesKey(encryptionKeyBase64)
        }
        keyRing = parsed
        currentKeyId = when {
            keyRing.isEmpty() -> null
            !activeKeyId.isNullOrBlank() -> {
                require(keyRing.containsKey(activeKeyId)) {
                    "Active encryption key id '$activeKeyId' not found in keyRing (${keyRing.keys})"
                }
                activeKeyId
            }
            else -> keyRing.keys.last()
        }
    }

    val isEncryptionEnabled: Boolean get() = currentKeyId != null

    fun maskForAudit(obj: JsonObject): JsonObject {
        if (maskedFields.isEmpty()) return obj
        return maskObject(obj)
    }

    /**
     * Encrypts live workflow state (context_data / outbox) WITHOUT destructive masking,
     * preserving sensitive values needed after ASYNC_WAIT or during compensation.
     */
    fun encryptForStorage(obj: JsonObject): JsonObject {
        val keyId = currentKeyId ?: return obj
        val key = keyRing.getValue(keyId)
        return encryptObject(obj, keyId, key)
    }

    /**
     * Masks configured PII/PCI fields AND encrypts (if enabled) for immutable audit events.
     */
    fun protectAuditPayload(obj: JsonObject): JsonObject {
        val masked = maskForAudit(obj)
        val keyId = currentKeyId ?: return masked
        val key = keyRing.getValue(keyId)
        return encryptObject(masked, keyId, key)
    }

    fun unprotectFromStorage(rawJson: String): JsonObject {
        val parsed = json.decodeFromString(JsonObject.serializer(), rawJson)
        val encValue = parsed[ENC_FIELD]?.jsonPrimitive?.content ?: return parsed
        val sepIdx = encValue.indexOf(':')
        if (sepIdx <= 0) return parsed

        val keyId = encValue.substring(0, sepIdx)
        val payloadB64 = encValue.substring(sepIdx + 1)
        val key = keyRing[keyId]
            ?: throw IllegalStateException("Encrypted payload uses key '$keyId' which is not in the configured keyRing")

        val combined = Base64.getDecoder().decode(payloadB64)
        val iv = combined.copyOfRange(0, GCM_IV_BYTES)
        val ciphertext = combined.copyOfRange(GCM_IV_BYTES, combined.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
        val plaintext = cipher.doFinal(ciphertext)
        return json.decodeFromString(JsonObject.serializer(), String(plaintext, Charsets.UTF_8))
    }

    private fun encryptObject(obj: JsonObject, keyId: String, key: SecretKey): JsonObject {
        val plaintext = json.encodeToString(JsonObject.serializer(), obj).toByteArray(Charsets.UTF_8)
        val iv = ByteArray(GCM_IV_BYTES).also { random.nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
        val ciphertext = cipher.doFinal(plaintext)
        val combined = ByteArray(iv.size + ciphertext.size)
        System.arraycopy(iv, 0, combined, 0, iv.size)
        System.arraycopy(ciphertext, 0, combined, iv.size, ciphertext.size)
        val encoded = "$keyId:" + Base64.getEncoder().encodeToString(combined)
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

    private fun decodeAesKey(b64: String): SecretKey {
        val raw = Base64.getDecoder().decode(b64.trim())
        require(raw.size == 16 || raw.size == 24 || raw.size == 32) {
            "AES key must be 128, 192, or 256 bits (got ${raw.size * 8} bits)"
        }
        return SecretKeySpec(raw, "AES")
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
            val singleKey = System.getenv("ENCRYPTION_KEY_BASE64")
            val keysEnv = System.getenv("ENCRYPTION_KEYS")
                ?.split(",")
                ?.mapNotNull { entry ->
                    val idx = entry.indexOf(':')
                    if (idx > 0) entry.substring(0, idx).trim() to entry.substring(idx + 1).trim() else null
                }
                ?.toMap()
                ?: emptyMap()
            val activeId = System.getenv("ENCRYPTION_ACTIVE_KEY_ID")?.takeIf { it.isNotBlank() }
            return SensitiveDataProtector(
                maskedFields = fields,
                encryptionKeyBase64 = singleKey,
                encryptionKeys = keysEnv,
                activeKeyId = activeId
            )
        }
    }
}
