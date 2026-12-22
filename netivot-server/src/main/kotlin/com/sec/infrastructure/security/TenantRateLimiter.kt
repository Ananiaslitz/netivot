package com.sec.infrastructure.security

import io.github.resilience4j.micrometer.tagged.TaggedRateLimiterMetrics
import io.github.resilience4j.ratelimiter.RateLimiterConfig
import io.github.resilience4j.ratelimiter.RateLimiterRegistry
import io.micrometer.core.instrument.MeterRegistry
import java.time.Duration

/**
 * Per-tenant token-bucket rate limiter backed by Resilience4j RateLimiterRegistry.
 */
class TenantRateLimiter(
    limitForPeriod: Int = System.getenv("TENANT_RATE_LIMIT_PER_SEC")?.toIntOrNull() ?: 500,
    refreshPeriod: Duration = Duration.ofSeconds(1),
    meterRegistry: MeterRegistry? = null
) {
    private val registry: RateLimiterRegistry = RateLimiterRegistry.of(
        RateLimiterConfig.custom()
            .limitForPeriod(limitForPeriod.coerceAtLeast(1))
            .limitRefreshPeriod(refreshPeriod)
            .timeoutDuration(Duration.ZERO)
            .build()
    )

    init {
        if (meterRegistry != null) {
            TaggedRateLimiterMetrics.ofRateLimiterRegistry(registry).bindTo(meterRegistry)
        }
    }

    fun tryAcquire(tenantId: String): Boolean {
        return registry.rateLimiter("tenant:$tenantId").acquirePermission()
    }
}
