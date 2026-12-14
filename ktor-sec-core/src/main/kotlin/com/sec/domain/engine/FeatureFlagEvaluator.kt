package com.sec.domain.engine

import com.sec.domain.model.FeatureFlag
import com.sec.domain.model.FlagEvaluationResult
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

/**
 * Stateless, deterministic Feature Flag 2.0 evaluator:
 * 1. Disabled guard -> false
 * 2. Ordered CEL targeting rules -> first match wins (RULE_MATCH)
 * 3. Monotonic SHA-256 bucketing (0..9999 basis points) with per-flag salt and configurable stickinessKey
 *    - Weighted variants (A/B/n) if configured (VARIANT_BUCKET)
 *    - Percentage rollout otherwise (PERCENTAGE_BUCKET)
 */
class FeatureFlagEvaluator(
    private val conditionEvaluator: ConditionEvaluator = ConditionEvaluator()
) {
    fun evaluateAll(
        flags: List<FeatureFlag>,
        tenantId: String,
        correlationId: String,
        payload: JsonObject
    ): Map<String, JsonElement> =
        evaluateAllDetailed(flags, tenantId, correlationId, payload).mapValues { it.value.value }

    fun evaluateAllDetailed(
        flags: List<FeatureFlag>,
        tenantId: String,
        correlationId: String,
        payload: JsonObject
    ): Map<String, FlagEvaluationResult> {
        if (flags.isEmpty()) return emptyMap()
        val prepared = conditionEvaluator.preparePayload(payload)
        return flags.associate { flag ->
            flag.key to evaluatePrepared(flag, tenantId, correlationId, payload, prepared)
        }
    }

    fun evaluate(
        flag: FeatureFlag,
        tenantId: String,
        correlationId: String,
        payload: JsonObject
    ): FlagEvaluationResult {
        val prepared = conditionEvaluator.preparePayload(payload)
        return evaluatePrepared(flag, tenantId, correlationId, payload, prepared)
    }

    private fun evaluatePrepared(
        flag: FeatureFlag,
        tenantId: String,
        correlationId: String,
        payload: JsonObject,
        preparedPayload: Map<String, Any?>
    ): FlagEvaluationResult {
        if (!flag.enabled) {
            return FlagEvaluationResult(flag.key, JsonPrimitive(false), "DISABLED")
        }

        // Layer 1: Ordered CEL targeting rules
        for (rule in flag.rules) {
            if (conditionEvaluator.evaluatePrepared(rule.condition, preparedPayload)) {
                return FlagEvaluationResult(flag.key, rule.value, "RULE_MATCH")
            }
        }

        // Layer 2: Consistent SHA-256 bucketing (0..9999)
        val stickinessVal = resolveStickinessValue(flag.stickinessKey, tenantId, correlationId, payload)
        val effectiveSalt = flag.salt.ifBlank { flag.key }
        val bucket = basisPointsBucket("${flag.key}:$effectiveSalt:$stickinessVal")

        // Layer 3a: Weighted A/B/n variants
        if (flag.variants.isNotEmpty()) {
            var cumulative = 0
            for (variant in flag.variants) {
                cumulative += variant.weight * 100
                if (bucket < cumulative) {
                    return FlagEvaluationResult(flag.key, variant.value, "VARIANT_BUCKET", bucket, variant.name)
                }
            }
            return FlagEvaluationResult(flag.key, flag.value, "DEFAULT_FALLBACK", bucket)
        }

        // Layer 3b: Monotonic percentage rollout (0..100%)
        val threshold = flag.rolloutPercentage * 100
        return if (bucket < threshold) {
            FlagEvaluationResult(flag.key, flag.value, "PERCENTAGE_MATCH", bucket)
        } else {
            FlagEvaluationResult(flag.key, JsonPrimitive(false), "PERCENTAGE_MISS", bucket)
        }
    }

    private fun resolveStickinessValue(
        stickinessKey: String,
        tenantId: String,
        correlationId: String,
        payload: JsonObject
    ): String {
        val key = stickinessKey.trim()
        return when {
            key.isEmpty() || key == "correlation_id" -> correlationId
            key == "tenant_id" -> tenantId
            key.startsWith("payload.") -> {
                extractPath(payload, key.removePrefix("payload.")) ?: correlationId
            }
            else -> extractPath(payload, key) ?: correlationId
        }
    }

    private fun extractPath(obj: JsonObject, path: String): String? {
        var current: JsonElement = obj
        for (part in path.split('.')) {
            val map = current as? JsonObject ?: return null
            current = map[part] ?: return null
        }
        return (current as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
    }

    companion object {
        fun basisPointsBucket(seed: String): Int {
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(seed.toByteArray(StandardCharsets.UTF_8))
            val raw = ((digest[0].toInt() and 0xFF) shl 24) or
                ((digest[1].toInt() and 0xFF) shl 16) or
                ((digest[2].toInt() and 0xFF) shl 8) or
                (digest[3].toInt() and 0xFF)
            return ((raw.toLong() and 0xFFFFFFFFL) % 10_000L).toInt()
        }
    }
}
