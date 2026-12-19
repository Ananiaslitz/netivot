package com.sec.application.usecase

import com.sec.domain.model.TenancyMode
import com.sec.domain.model.Tenant
import com.sec.domain.model.TenantAlreadyExistsException
import com.sec.domain.model.TenantNotFoundException
import com.sec.domain.model.TenantSlug
import com.sec.domain.model.TenantStatus
import com.sec.domain.model.TenantSuspendedException
import com.sec.domain.model.TenantValidationException
import com.sec.domain.port.TenantRepository
import kotlinx.serialization.json.JsonObject
import java.time.Instant

class TenantUseCase(
    private val tenantRepository: TenantRepository,
    private val tenancyMode: TenancyMode = TenancyMode.STRICT
) {
    suspend fun listTenants(): List<Tenant> = tenantRepository.findAll()

    suspend fun getTenant(id: String): Tenant {
        val slug = TenantSlug.validate(id)
        return tenantRepository.findById(slug)
            ?: throw TenantNotFoundException("Tenant '$slug' not found")
    }

    suspend fun createTenant(
        id: String,
        name: String,
        metadata: JsonObject = JsonObject(emptyMap())
    ): Tenant {
        val slug = TenantSlug.validate(id)
        val trimmedName = name.trim()
        if (trimmedName.isEmpty() || trimmedName.length > 128) {
            throw TenantValidationException("Tenant name must be between 1 and 128 characters")
        }
        if (tenantRepository.findById(slug) != null) {
            throw TenantAlreadyExistsException("Tenant '$slug' already exists")
        }
        val now = Instant.now()
        return tenantRepository.create(
            Tenant(
                id = slug,
                name = trimmedName,
                status = TenantStatus.ACTIVE,
                metadata = metadata,
                createdAt = now,
                updatedAt = now
            )
        )
    }

    suspend fun updateStatus(id: String, status: TenantStatus): Tenant {
        val slug = TenantSlug.validate(id)
        if (slug == "default" && status == TenantStatus.SUSPENDED) {
            throw TenantValidationException("The 'default' tenant cannot be suspended")
        }
        return tenantRepository.updateStatus(slug, status)
            ?: throw TenantNotFoundException("Tenant '$slug' not found")
    }

    suspend fun ensureActiveTenant(rawTenantId: String): Tenant {
        val slug = TenantSlug.validate(rawTenantId)
        val existing = tenantRepository.findById(slug)
        if (existing != null) {
            if (existing.status == TenantStatus.SUSPENDED) {
                throw TenantSuspendedException("Tenant '$slug' is suspended")
            }
            return existing
        }

        if (tenancyMode == TenancyMode.STRICT) {
            throw TenantNotFoundException("Tenant '$slug' is not registered")
        }

        val now = Instant.now()
        val created = tenantRepository.createIfAbsent(
            Tenant(
                id = slug,
                name = slug,
                status = TenantStatus.ACTIVE,
                metadata = JsonObject(emptyMap()),
                createdAt = now,
                updatedAt = now
            )
        )
        if (created.status == TenantStatus.SUSPENDED) {
            throw TenantSuspendedException("Tenant '$slug' is suspended")
        }
        return created
    }
}
