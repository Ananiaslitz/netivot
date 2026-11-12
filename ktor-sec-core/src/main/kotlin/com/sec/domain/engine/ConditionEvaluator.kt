package com.sec.domain.engine

import com.sec.domain.model.ConditionEvaluationException
import dev.cel.common.CelValidationException
import dev.cel.common.types.MapType
import dev.cel.common.types.SimpleType
import dev.cel.compiler.CelCompilerFactory
import dev.cel.runtime.CelEvaluationException
import dev.cel.runtime.CelRuntime
import dev.cel.runtime.CelRuntimeFactory
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import java.util.Collections

class ConditionEvaluator(
    private val maxCacheSize: Int = 1024
) {

    private val compiler = CelCompilerFactory.standardCelCompilerBuilder()
        .addVar("payload", MapType.create(SimpleType.STRING, SimpleType.DYN))
        .setResultType(SimpleType.BOOL)
        .build()

    private val runtime = CelRuntimeFactory.standardCelRuntimeBuilder().build()

    // Bounded LRU cache to prevent unbounded heap growth
    private val programCache: MutableMap<String, CelRuntime.Program> = Collections.synchronizedMap(
        object : LinkedHashMap<String, CelRuntime.Program>(128, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CelRuntime.Program>?): Boolean {
                return size > maxCacheSize
            }
        }
    )

    fun validateSyntax(expression: String) {
        try {
            compileAndCache(expression)
        } catch (e: CelValidationException) {
            throw ConditionEvaluationException("Invalid CEL expression '$expression': ${e.message}", e)
        }
    }

    fun preparePayload(contextData: JsonObject): Map<String, Any?> = toCelMap(contextData)

    fun evaluate(expression: String, contextData: JsonObject): Boolean {
        return evaluatePrepared(expression, preparePayload(contextData))
    }

    fun evaluatePrepared(expression: String, preparedPayload: Map<String, Any?>): Boolean {
        return try {
            val program = compileAndCache(expression)
            val result = program.eval(mapOf("payload" to preparedPayload))
            result as? Boolean ?: throw ConditionEvaluationException(
                "CEL expression '$expression' did not return a Boolean, got: ${result?.javaClass?.simpleName}"
            )
        } catch (e: CelValidationException) {
            throw ConditionEvaluationException("Invalid CEL expression '$expression': ${e.message}", e)
        } catch (e: CelEvaluationException) {
            if (e.message?.contains("No such key", ignoreCase = true) == true) {
                false
            } else {
                throw ConditionEvaluationException("Failed to evaluate CEL expression '$expression': ${e.message}", e)
            }
        }
    }

    private fun compileAndCache(expression: String): CelRuntime.Program {
        synchronized(programCache) {
            programCache[expression]?.let { return it }
        }
        val ast = compiler.compile(expression).ast
        val program = runtime.createProgram(ast)
        synchronized(programCache) {
            programCache.putIfAbsent(expression, program)
            return programCache[expression] ?: program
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
