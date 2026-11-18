package com.sec.domain.port

import com.sec.domain.model.ActionSpec
import kotlinx.serialization.json.JsonObject
import java.util.UUID

sealed class ActionResult {
    data class Success(
        val statusCode: Int,
        val body: JsonObject
    ) : ActionResult()

    data class Failure(
        val statusCode: Int? = null,
        val errorMessage: String,
        val body: JsonObject? = null
    ) : ActionResult()
}

interface ActionDispatcherPort {
    suspend fun dispatch(
        action: ActionSpec,
        executionId: UUID,
        idempotencyKey: String,
        traceId: String?,
        payload: JsonObject,
        fencingToken: Long? = null
    ): ActionResult
}
