package com.sec.domain.engine

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject

object JsonMerge {
    fun merge(base: JsonObject, overlay: JsonObject): JsonObject {
        if (overlay.isEmpty()) return base
        if (base.isEmpty()) return overlay
        return buildJsonObject {
            base.forEach { (k, v) -> put(k, v) }
            overlay.forEach { (k, v) ->
                val existing = base[k]
                if (existing is JsonObject && v is JsonObject) {
                    put(k, merge(existing, v))
                } else {
                    put(k, v)
                }
            }
        }
    }
}
