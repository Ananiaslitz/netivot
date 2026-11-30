package com.sec.domain.model

import com.sec.application.usecase.TenantUseCase
import com.sec.domain.port.TenantRepository
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.time.Instant

class TenantValidationTest {

    private class InMemoryTenantRepository : TenantRepository {
        private val store = linkedMapOf(
            "default" to Tenant(
                id = "default",
                name = "Default Tenant",
                status = TenantStatus.ACTIVE,
                createdAt = Instant.now(),
                updatedAt = Instant.now()
            )
        )

        override suspend fun findById(id: String): Tenant? = store[id]
        override suspend fun findAll(): List<Tenant> = store.values.toList()
        override suspend fun create(tenant: Tenant): Tenant {
            store[tenant.id] = tenant
            return tenant
        }
        override suspend fun createIfAbsent(tenant: Tenant): Tenant = store.getOrPut(tenant.id) { tenant }
        override suspend fun updateStatus(id: String, status: TenantStatus): Tenant? {
            val existing = store[id] ?: return null
            val updated = existing.copy(status = status, updatedAt = Instant.now())
            store[id] = updated
            return updated
        }
    }

    @Test
    fun `TenantSlug accepts 1-char, 64-char, hyphens and underscores`() {
        assertEquals("a", TenantSlug.validate("a"))
        val maxSlug = "a".repeat(64)
        assertEquals(maxSlug, TenantSlug.validate(maxSlug))
        assertEquals("bank_01-prod", TenantSlug.validate("bank_01-prod"))
    }

    @Test
    fun `TenantSlug rejects blank, 65-char overflow, uppercase, spaces, and injection chars`() {
        assertThrows(TenantValidationException::class.java) { TenantSlug.validate("") }
        assertThrows(TenantValidationException::class.java) { TenantSlug.validate("   ") }
        assertThrows(TenantValidationException::class.java) { TenantSlug.validate("a".repeat(65)) }
        assertThrows(TenantValidationException::class.java) { TenantSlug.validate("AcmeProd") }
        assertThrows(TenantValidationException::class.java) { TenantSlug.validate("acme prod") }
        assertThrows(TenantValidationException::class.java) { TenantSlug.validate("../etc/passwd") }
        assertThrows(TenantValidationException::class.java) { TenantSlug.validate("tenant;DROP TABLE") }
    }

    @Test
    fun `STRICT mode rejects unregistered tenant and allows registered active tenant`() = runBlocking {
        val repo = InMemoryTenantRepository()
        val useCase = TenantUseCase(repo, TenancyMode.STRICT)

        assertThrows(TenantNotFoundException::class.java) {
            runBlocking { useCase.ensureActiveTenant("ghost-tenant") }
        }

        val created = useCase.createTenant("acme-prod", "Acme Production")
        assertEquals(TenantStatus.ACTIVE, created.status)
        assertEquals("acme-prod", useCase.ensureActiveTenant("acme-prod").id)
    }

    @Test
    fun `createTenant rejects duplicates and protects default tenant from suspension`() = runBlocking {
        val repo = InMemoryTenantRepository()
        val useCase = TenantUseCase(repo, TenancyMode.STRICT)

        useCase.createTenant("bank-a", "Bank A")
        assertThrows(TenantAlreadyExistsException::class.java) {
            runBlocking { useCase.createTenant("bank-a", "Duplicate") }
        }
        assertThrows(TenantValidationException::class.java) {
            runBlocking { useCase.updateStatus("default", TenantStatus.SUSPENDED) }
        }
        Unit
    }

    @Test
    fun `SUSPENDED tenant blocks ensureActiveTenant until re-activated`() = runBlocking {
        val repo = InMemoryTenantRepository()
        val useCase = TenantUseCase(repo, TenancyMode.STRICT)
        useCase.createTenant("bank-b", "Bank B")
        useCase.updateStatus("bank-b", TenantStatus.SUSPENDED)

        assertThrows(TenantSuspendedException::class.java) {
            runBlocking { useCase.ensureActiveTenant("bank-b") }
        }

        useCase.updateStatus("bank-b", TenantStatus.ACTIVE)
        assertEquals(TenantStatus.ACTIVE, useCase.ensureActiveTenant("bank-b").status)
    }

    @Test
    fun `AUTO_PROVISION mode creates missing tenant idempotently`() = runBlocking {
        val repo = InMemoryTenantRepository()
        val useCase = TenantUseCase(repo, TenancyMode.AUTO_PROVISION)

        val t = useCase.ensureActiveTenant("new-coop")
        assertEquals("new-coop", t.id)
        assertEquals(TenantStatus.ACTIVE, t.status)
    }
}
