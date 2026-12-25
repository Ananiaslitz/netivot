package com.sec.domain.port

import com.sec.domain.model.UuidV7
import kotlinx.serialization.json.JsonObject
import java.time.Instant
import java.util.UUID

enum class HumanTaskStatus {
    PENDING,
    CLAIMED,
    COMPLETED,
    REJECTED,
    EXPIRED
}

data class HumanTask(
    val id: UUID = UuidV7.generate(),
    val tenantId: String,
    val executionId: UUID,
    val stateName: String,
    val title: String,
    val assignee: String? = null,
    val candidateGroups: List<String> = emptyList(),
    val formSchema: JsonObject = JsonObject(emptyMap()),
    val formData: JsonObject = JsonObject(emptyMap()),
    val status: HumanTaskStatus = HumanTaskStatus.PENDING,
    val claimedBy: String? = null,
    val completedBy: String? = null,
    val slaExpiresAt: Instant? = null,
    val createdAt: Instant = Instant.now(),
    val updatedAt: Instant = Instant.now()
)

interface HumanTaskRepository {
    suspend fun create(task: HumanTask): HumanTask
    suspend fun findById(id: UUID): HumanTask?
    suspend fun listInbox(
        tenantId: String,
        status: HumanTaskStatus? = null,
        assignee: String? = null,
        limit: Int = 50
    ): List<HumanTask>
    suspend fun claim(taskId: UUID, actor: String, tenantId: String? = null): HumanTask?
    suspend fun complete(taskId: UUID, actor: String, approved: Boolean, formData: JsonObject, tenantId: String? = null): HumanTask?
}
