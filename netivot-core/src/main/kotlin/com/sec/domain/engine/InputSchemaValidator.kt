package com.sec.domain.engine

import com.sec.domain.model.InputPropertySchema
import com.sec.domain.model.InputSchema
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull

object InputSchemaValidator {

    fun validate(payload: JsonObject, schema: InputSchema?) {
        if (schema == null) return

        for (field in schema.required) {
            val value = payload[field]
            require(value != null && value !is JsonNull) {
                "Input validation failed: missing required field '$field'"
            }
        }

        for ((field, propSchema) in schema.properties) {
            val value = payload[field] ?: continue
            if (value is JsonNull) continue
            validateProperty(field, value, propSchema)
        }
    }

    private fun validateProperty(field: String, value: JsonElement, schema: InputPropertySchema) {
        when (schema.type.lowercase()) {
            "string" -> {
                val str = (value as? JsonPrimitive)?.takeIf { it.isString }?.content
                    ?: throw IllegalArgumentException("Input validation failed: field '$field' must be a string")
                schema.minLength?.let {
                    require(str.length >= it) { "Input validation failed: field '$field' length must be >= $it" }
                }
                schema.maxLength?.let {
                    require(str.length <= it) { "Input validation failed: field '$field' length must be <= $it" }
                }
                schema.pattern?.let { pat ->
                    require(Regex(pat).matches(str)) {
                        "Input validation failed: field '$field' does not match pattern '$pat'"
                    }
                }
            }
            "number" -> {
                val num = (value as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull
                    ?: throw IllegalArgumentException("Input validation failed: field '$field' must be a number")
                schema.minimum?.let {
                    require(num >= it) { "Input validation failed: field '$field' must be >= $it" }
                }
                schema.maximum?.let {
                    require(num <= it) { "Input validation failed: field '$field' must be <= $it" }
                }
            }
            "integer" -> {
                val num = (value as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull
                    ?: throw IllegalArgumentException("Input validation failed: field '$field' must be an integer")
                schema.minimum?.let {
                    require(num.toDouble() >= it) { "Input validation failed: field '$field' must be >= $it" }
                }
                schema.maximum?.let {
                    require(num.toDouble() <= it) { "Input validation failed: field '$field' must be <= $it" }
                }
            }
            "boolean" -> {
                (value as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull
                    ?: throw IllegalArgumentException("Input validation failed: field '$field' must be a boolean")
            }
            "object" -> {
                require(value is JsonObject) { "Input validation failed: field '$field' must be an object" }
            }
            "array" -> {
                require(value is JsonArray) { "Input validation failed: field '$field' must be an array" }
            }
            else -> throw IllegalArgumentException("Unsupported input_schema property type '${schema.type}' for '$field'")
        }
    }
}
