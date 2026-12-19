package com.sec.domain.engine

import com.sec.domain.model.WorkflowValidationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

object JsonMerge {
    const val DEFAULT_MAX_BYTES = 262_144 // 256 KB
    const val DEFAULT_MAX_DEPTH = 32

    fun merge(
        base: JsonObject,
        overlay: JsonObject,
        maxBytes: Int = DEFAULT_MAX_BYTES,
        maxDepth: Int = DEFAULT_MAX_DEPTH
    ): JsonObject {
        if (overlay.isEmpty()) return base
        if (base.isEmpty()) {
            validateLimits(overlay, maxBytes, maxDepth)
            return overlay
        }
        val merged = deepMerge(base, overlay, 0, maxDepth)
        validateLimits(merged, maxBytes, maxDepth)
        return merged
    }

    fun mergeAll(
        base: JsonObject,
        overlays: List<JsonObject>,
        maxBytes: Int = DEFAULT_MAX_BYTES,
        maxDepth: Int = DEFAULT_MAX_DEPTH
    ): JsonObject {
        var current = base
        for (overlay in overlays) {
            if (overlay.isEmpty()) continue
            current = if (current.isEmpty()) overlay else deepMerge(current, overlay, 0, maxDepth)
        }
        if (current !== base) {
            validateLimits(current, maxBytes, maxDepth)
        }
        return current
    }

    private fun deepMerge(base: JsonObject, overlay: JsonObject, depth: Int, maxDepth: Int): JsonObject {
        if (depth > maxDepth) {
            throw WorkflowValidationException("JSON merge depth exceeded limit ($maxDepth)")
        }
        return buildJsonObject {
            base.forEach { (k, v) -> put(k, v) }
            overlay.forEach { (k, v) ->
                val existing = base[k]
                if (existing is JsonObject && v is JsonObject) {
                    put(k, deepMerge(existing, v, depth + 1, maxDepth))
                } else {
                    put(k, v)
                }
            }
        }
    }

    private fun validateLimits(obj: JsonObject, maxBytes: Int, maxDepth: Int) {
        val estimated = estimateJsonBytes(obj, 0, maxDepth)
        if (estimated > maxBytes) {
            throw WorkflowValidationException(
                "Merged context_data size ($estimated bytes) exceeds limit ($maxBytes bytes)"
            )
        }
    }

    internal fun estimateJsonBytes(element: JsonElement, depth: Int, maxDepth: Int): Int {
        if (depth > maxDepth) {
            throw WorkflowValidationException("JSON depth exceeded limit ($maxDepth)")
        }
        return when (element) {
            is JsonNull -> 4
            is JsonPrimitive -> element.content.length + if (element.isString) 2 else 0
            is JsonArray -> {
                var sum = 2
                for ((i, item) in element.withIndex()) {
                    if (i > 0) sum += 1
                    sum += estimateJsonBytes(item, depth + 1, maxDepth)
                }
                sum
            }
            is JsonObject -> {
                var sum = 2
                var first = true
                for ((k, v) in element) {
                    if (!first) sum += 1
                    first = false
                    sum += k.length + 3 // "k":
                    sum += estimateJsonBytes(v, depth + 1, maxDepth)
                }
                sum
            }
        }
    }
}
