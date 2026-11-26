package com.sec.domain.model

import kotlinx.serialization.json.JsonObject
import java.time.Instant

enum class TenantStatus {
    ACTIVE,
    SUSPENDED
}

enum class TenancyMode {
    STRICT,
    AUTO_PROVISION
}

object TenantSlug {
    private val SLUG_REGEX = Regex("^[a-z0-9][a-z0-9_-]{0,63}$")

    fun validate(raw: String): String {
        if (raw.isBlank()) {
            throw TenantValidationException("Tenant ID must not be blank")
        }
        if (raw.length > 64) {
            throw TenantValidationException("Tenant ID must not exceed 64 characters")
        }
        if (!SLUG_REGEX.matches(raw)) {
            throw TenantValidationException(
                "Invalid tenant ID '$raw': must match ^[a-z0-9][a-z0-9_-]{0,63}$"
            )
        }
        return raw
    }
}

data class Tenant(
    val id: String,
    val name: String,
    val status: TenantStatus = TenantStatus.ACTIVE,
    val metadata: JsonObject = JsonObject(emptyMap()),
    val createdAt: Instant,
    val updatedAt: Instant
)
