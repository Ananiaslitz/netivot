package com.sec.domain.port

import com.sec.domain.model.WorkflowDefinition

interface DefinitionRepository {
    suspend fun upsertAndVerify(definition: WorkflowDefinition)
    suspend fun loadPersistedVersions(parser: (String) -> WorkflowDefinition) {}
    suspend fun findLatest(name: String): WorkflowDefinition?
    suspend fun findByNameAndVersion(name: String, version: String): WorkflowDefinition?
    suspend fun findAllLatest(): List<WorkflowDefinition>
}
