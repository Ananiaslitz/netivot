package com.sec.infrastructure.flags

import com.sec.application.usecase.FeatureFlagUseCase
import dev.openfeature.sdk.EvaluationContext
import dev.openfeature.sdk.FeatureProvider
import dev.openfeature.sdk.Metadata
import dev.openfeature.sdk.ProviderEvaluation
import dev.openfeature.sdk.Reason
import dev.openfeature.sdk.Structure
import dev.openfeature.sdk.Value
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull

/**
 * CNCF OpenFeature FeatureProvider backed by Netivot's deterministic FeatureFlagUseCase.
 */
class NetivotOpenFeatureProvider(
    private val featureFlagUseCase: FeatureFlagUseCase
) : FeatureProvider {

    override fun getMetadata(): Metadata = Metadata { "Netivot Deterministic Feature Flag Provider" }

    override fun getBooleanEvaluation(key: String, defaultValue: Boolean, ctx: EvaluationContext?): ProviderEvaluation<Boolean> {
        val (tenantId, corrId, payload) = extractContext(ctx)
        val res = runBlocking { featureFlagUseCase.resolveFlagsDetailed(tenantId, corrId, payload) }[key]
            ?: return fallback(defaultValue)
        val boolVal = (res.value as? JsonPrimitive)?.booleanOrNull ?: return fallback(defaultValue)
        return ProviderEvaluation.builder<Boolean>()
            .value(boolVal)
            .variant(res.variant ?: "default")
            .reason(mapReason(res.reason))
            .build()
    }

    override fun getStringEvaluation(key: String, defaultValue: String, ctx: EvaluationContext?): ProviderEvaluation<String> {
        val (tenantId, corrId, payload) = extractContext(ctx)
        val res = runBlocking { featureFlagUseCase.resolveFlagsDetailed(tenantId, corrId, payload) }[key]
            ?: return fallback(defaultValue)
        val strVal = (res.value as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return fallback(defaultValue)
        return ProviderEvaluation.builder<String>()
            .value(strVal)
            .variant(res.variant ?: "default")
            .reason(mapReason(res.reason))
            .build()
    }

    override fun getIntegerEvaluation(key: String, defaultValue: Int, ctx: EvaluationContext?): ProviderEvaluation<Int> {
        val (tenantId, corrId, payload) = extractContext(ctx)
        val res = runBlocking { featureFlagUseCase.resolveFlagsDetailed(tenantId, corrId, payload) }[key]
            ?: return fallback(defaultValue)
        val intVal = (res.value as? JsonPrimitive)?.intOrNull ?: return fallback(defaultValue)
        return ProviderEvaluation.builder<Int>()
            .value(intVal)
            .variant(res.variant ?: "default")
            .reason(mapReason(res.reason))
            .build()
    }

    override fun getDoubleEvaluation(key: String, defaultValue: Double, ctx: EvaluationContext?): ProviderEvaluation<Double> {
        val (tenantId, corrId, payload) = extractContext(ctx)
        val res = runBlocking { featureFlagUseCase.resolveFlagsDetailed(tenantId, corrId, payload) }[key]
            ?: return fallback(defaultValue)
        val dblVal = (res.value as? JsonPrimitive)?.doubleOrNull ?: return fallback(defaultValue)
        return ProviderEvaluation.builder<Double>()
            .value(dblVal)
            .variant(res.variant ?: "default")
            .reason(mapReason(res.reason))
            .build()
    }

    override fun getObjectEvaluation(key: String, defaultValue: Value, ctx: EvaluationContext?): ProviderEvaluation<Value> {
        val (tenantId, corrId, payload) = extractContext(ctx)
        val res = runBlocking { featureFlagUseCase.resolveFlagsDetailed(tenantId, corrId, payload) }[key]
            ?: return fallback(defaultValue)
        return ProviderEvaluation.builder<Value>()
            .value(toOpenFeatureValue(res.value))
            .variant(res.variant ?: "default")
            .reason(mapReason(res.reason))
            .build()
    }

    private fun extractContext(ctx: EvaluationContext?): Triple<String, String, JsonObject> {
        val tenantId = ctx?.getValue("tenant_id")?.asString()?.takeIf { it.isNotBlank() } ?: "default"
        val corrId = ctx?.targetingKey?.takeIf { it.isNotBlank() } ?: "anonymous"
        val map = mutableMapOf<String, JsonElement>()
        ctx?.asMap()?.forEach { (k, v) ->
            if (k != "tenant_id") map[k] = toJsonElement(v)
        }
        return Triple(tenantId, corrId, JsonObject(map))
    }

    private fun toJsonElement(v: Value): JsonElement = when {
        v.isNull -> JsonNull
        v.isBoolean -> JsonPrimitive(v.asBoolean())
        v.isNumber -> JsonPrimitive(v.asDouble())
        v.isString -> JsonPrimitive(v.asString())
        v.isList -> JsonArray(v.asList().map { toJsonElement(it) })
        v.isStructure -> JsonObject(v.asStructure().asMap().mapValues { toJsonElement(it.value) })
        else -> JsonPrimitive(v.toString())
    }

    private fun toOpenFeatureValue(el: JsonElement): Value = when (el) {
        is JsonNull -> Value()
        is JsonPrimitive -> when {
            el.isString -> Value(el.content)
            el.booleanOrNull != null -> Value(el.booleanOrNull!!)
            el.intOrNull != null -> Value(el.intOrNull!!)
            el.doubleOrNull != null -> Value(el.doubleOrNull!!)
            else -> Value(el.content)
        }
        is JsonArray -> Value(el.map { toOpenFeatureValue(it) })
        is JsonObject -> {
            val s: Structure = dev.openfeature.sdk.MutableStructure(el.mapValues { toOpenFeatureValue(it.value) })
            Value(s)
        }
    }

    private fun mapReason(reason: String): String = when (reason.uppercase()) {
        "TENANT_OVERRIDE" -> Reason.STATIC.name
        "RULE_MATCH" -> Reason.TARGETING_MATCH.name
        "VARIANT_BUCKET", "PERCENTAGE_ROLLOUT" -> Reason.SPLIT.name
        else -> Reason.DEFAULT.name
    }

    private fun <T> fallback(defaultValue: T): ProviderEvaluation<T> =
        ProviderEvaluation.builder<T>().value(defaultValue).reason(Reason.DEFAULT.name).build()
}
