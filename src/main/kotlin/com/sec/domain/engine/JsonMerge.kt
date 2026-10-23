package com.sec.domain.engine

import com.sec.domain.model.WorkflowValidationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject

object JsonMerge {
    const val DEFAULT_MAX_BYTES = 262_144 // 256 KB

    fun merge(base: JsonObject, overlay: JsonObject, maxBytes: Int = DEFAULT_MAX_BYTES): JsonObject {
        if (overlay.isEmpty()) return base
        if (base.isEmpty()) return overlay
        val merged = deepMerge(base, overlay)
        val encodedSize = Json.encodeToString(JsonObject.serializer(), merged).length
        if (encodedSize > maxBytes) {
            throw WorkflowValidationException(
                "Merged context_data size ($encodedSize bytes) exceeds limit ($maxBytes bytes)"
            )
        }
        return merged
    }

    private fun deepMerge(base: JsonObject, overlay: JsonObject): JsonObject {
        return buildJsonObject {
            base.forEach { (k, v) -> put(k, v) }
            overlay.forEach { (k, v) ->
                val existing = base[k]
                if (existing is JsonObject && v is JsonObject) {
                    put(k, deepMerge(existing, v))
                } else {
                    put(k, v)
                }
            }
        }
    }
}
