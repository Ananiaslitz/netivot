package com.sec.domain.engine

import com.sec.domain.model.ConditionEvaluationException
import dev.cel.common.CelValidationException
import dev.cel.common.types.MapType
import dev.cel.common.types.SimpleType
import dev.cel.compiler.CelCompilerFactory
import dev.cel.runtime.CelEvaluationException
import dev.cel.runtime.CelRuntimeFactory
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import java.util.concurrent.ConcurrentHashMap

class ConditionEvaluator {

    private val compiler = CelCompilerFactory.standardCelCompilerBuilder()
        .addVar("payload", MapType.create(SimpleType.STRING, SimpleType.DYN))
        .setResultType(SimpleType.BOOL)
        .build()

    private val runtime = CelRuntimeFactory.standardCelRuntimeBuilder().build()

    private val programCache = ConcurrentHashMap<String, dev.cel.runtime.CelRuntime.Program>()

    fun validateSyntax(expression: String) {
        try {
            compileAndCache(expression)
        } catch (e: CelValidationException) {
            throw ConditionEvaluationException("Invalid CEL expression '$expression': ${e.message}", e)
        }
    }

    fun evaluate(expression: String, contextData: JsonObject): Boolean {
        return try {
            val program = compileAndCache(expression)
            val payloadMap = toCelMap(contextData)
            val result = program.eval(mapOf("payload" to payloadMap))
            result as? Boolean ?: throw ConditionEvaluationException(
                "CEL expression '$expression' did not return a Boolean, got: ${result?.javaClass?.simpleName}"
            )
        } catch (e: CelValidationException) {
            throw ConditionEvaluationException("Invalid CEL expression '$expression': ${e.message}", e)
        } catch (e: CelEvaluationException) {
            // Missing map keys (e.g. optional event fields) evaluate to false
            if (e.message?.contains("No such key", ignoreCase = true) == true ||
                e.message?.contains("no such key", ignoreCase = true) == true
            ) {
                false
            } else {
                throw ConditionEvaluationException("Failed to evaluate CEL expression '$expression': ${e.message}", e)
            }
        }
    }

    private fun compileAndCache(expression: String): dev.cel.runtime.CelRuntime.Program {
        return programCache.computeIfAbsent(expression) { expr ->
            val ast = compiler.compile(expr).ast
            runtime.createProgram(ast)
        }
    }

    private fun toCelMap(jsonObject: JsonObject): Map<String, Any?> {
        return jsonObject.entries.associate { (key, value) -> key to toCelValue(value) }
    }

    private fun toCelValue(element: JsonElement): Any? {
        return when (element) {
            is JsonNull -> null
            is JsonObject -> toCelMap(element)
            is JsonArray -> element.map { toCelValue(it) }
            is JsonPrimitive -> {
                if (element.isString) {
                    element.content
                } else {
                    element.booleanOrNull
                        ?: element.longOrNull
                        ?: element.doubleOrNull
                        ?: element.content
                }
            }
        }
    }
}
