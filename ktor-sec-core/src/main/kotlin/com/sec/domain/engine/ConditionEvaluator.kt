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
import java.util.concurrent.ConcurrentHashMap

class ConditionEvaluator(
    private val maxCacheSize: Int = 1024,
    private val maxExpressionLength: Int = 2048
) {

    private val compiler = CelCompilerFactory.standardCelCompilerBuilder()
        .addVar("payload", MapType.create(SimpleType.STRING, SimpleType.DYN))
        .addVar("flags", MapType.create(SimpleType.STRING, SimpleType.DYN))
        .setResultType(SimpleType.BOOL)
        .build()

    private val runtime = CelRuntimeFactory.standardCelRuntimeBuilder().build()

    // Lock-free fast-path reads via ConcurrentHashMap, bounded eviction via LRU order set
    private val fastCache = ConcurrentHashMap<String, CelRuntime.Program>(128)
    private val lruOrder: MutableMap<String, Boolean> = Collections.synchronizedMap(
        object : LinkedHashMap<String, Boolean>(128, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>?): Boolean {
                val shouldRemove = size > maxCacheSize
                if (shouldRemove && eldest != null) {
                    fastCache.remove(eldest.key)
                }
                return shouldRemove
            }
        }
    )

    fun validateSyntax(expression: String) {
        if (expression.length > maxExpressionLength) {
            throw ConditionEvaluationException(
                "CEL expression length (${expression.length}) exceeds max ($maxExpressionLength)"
            )
        }
        try {
            compileAndCache(expression)
        } catch (e: CelValidationException) {
            throw ConditionEvaluationException("Invalid CEL expression '$expression': ${e.message}", e)
        }
    }

    /**
     * Returns a lazy Map adapter over JsonObject, converting only keys actually read by CEL.
     */
    fun preparePayload(contextData: JsonObject): Map<String, Any?> = LazyJsonMap(contextData)

    fun evaluate(expression: String, contextData: JsonObject): Boolean {
        return evaluatePrepared(expression, preparePayload(contextData))
    }

    fun evaluatePrepared(expression: String, preparedPayload: Map<String, Any?>): Boolean {
        return try {
            val program = compileAndCache(expression)
            @Suppress("UNCHECKED_CAST")
            val flagsMap = (preparedPayload["_flags"] as? Map<String, Any?>) ?: emptyMap()
            val result = program.eval(mapOf("payload" to preparedPayload, "flags" to flagsMap))
            result as? Boolean ?: throw ConditionEvaluationException(
                "CEL expression '$expression' did not return a Boolean, got: ${result?.javaClass?.simpleName}"
            )
        } catch (e: CelValidationException) {
            throw ConditionEvaluationException("Invalid CEL expression '$expression': ${e.message}", e)
        } catch (e: CelEvaluationException) {
            val msg = e.message.orEmpty()
            if (msg.contains("No such key", ignoreCase = true) ||
                msg.contains("not present", ignoreCase = true)
            ) {
                false
            } else {
                throw ConditionEvaluationException("Failed to evaluate CEL expression '$expression': ${e.message}", e)
            }
        }
    }

    private fun compileAndCache(expression: String): CelRuntime.Program {
        fastCache[expression]?.let { return it }
        if (expression.length > maxExpressionLength) {
            throw ConditionEvaluationException("CEL expression exceeds max length ($maxExpressionLength)")
        }
        val ast = compiler.compile(expression).ast
        val program = runtime.createProgram(ast)
        val existing = fastCache.putIfAbsent(expression, program)
        if (existing == null) {
            synchronized(lruOrder) { lruOrder[expression] = true }
            return program
        }
        return existing
    }

    private class LazyJsonMap(private val obj: JsonObject) : AbstractMap<String, Any?>() {
        private val memo = HashMap<String, Any?>()

        override val entries: Set<Map.Entry<String, Any?>>
            get() = obj.entries.map { (k, _) ->
                java.util.AbstractMap.SimpleImmutableEntry(k, get(k))
            }.toSet()

        override fun containsKey(key: String): Boolean = obj.containsKey(key)

        override fun get(key: String): Any? {
            if (!obj.containsKey(key)) return null
            if (memo.containsKey(key)) return memo[key]
            val converted = toCelValue(obj.getValue(key))
            memo[key] = converted
            return converted
        }
    }

    private class LazyJsonList(private val arr: JsonArray) : AbstractList<Any?>() {
        private val memo = arrayOfNulls<Any?>(arr.size)
        private val initialized = BooleanArray(arr.size)

        override val size: Int get() = arr.size

        override fun get(index: Int): Any? {
            if (!initialized[index]) {
                memo[index] = toCelValue(arr[index])
                initialized[index] = true
            }
            return memo[index]
        }
    }

    companion object {
        private fun toCelValue(element: JsonElement): Any? {
            return when (element) {
                is JsonNull -> null
                is JsonObject -> LazyJsonMap(element)
                is JsonArray -> LazyJsonList(element)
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
}
