package com.sec.domain.port

import com.sec.domain.model.UuidV7
import kotlinx.serialization.json.JsonObject
import java.time.Instant
import java.util.UUID

data class AuditEntry(
    val id: UUID = UuidV7.generate(),
    val tenantId: String,
    val actor: String,
    val action: String,
    val resourceType: String,
    val resourceId: String,
    val details: JsonObject = JsonObject(emptyMap()),
    val createdAt: Instant = Instant.now()
)

interface AuditLogRepository {
    suspend fun record(entry: AuditEntry)
    suspend fun list(tenantId: String? = null, limit: Int = 50): List<AuditEntry>
    suspend fun ensureNextMonthlyPartition() {}
}
