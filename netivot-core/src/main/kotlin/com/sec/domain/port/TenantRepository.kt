package com.sec.domain.port

import com.sec.domain.model.Tenant
import com.sec.domain.model.TenantStatus

interface TenantRepository {
    suspend fun findById(id: String): Tenant?
    suspend fun findAll(): List<Tenant>
    suspend fun create(tenant: Tenant): Tenant
    suspend fun createIfAbsent(tenant: Tenant): Tenant
    suspend fun updateStatus(id: String, status: TenantStatus): Tenant?
}
