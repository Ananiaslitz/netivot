package com.sec.interfaces.rest

import com.sec.contracts.ErrorResponse
import com.sec.domain.model.ConditionEvaluationException
import com.sec.domain.model.ExecutionNotFoundException
import com.sec.domain.model.InvalidExecutionStateException
import com.sec.domain.model.OptimisticLockException
import com.sec.domain.model.TenantAlreadyExistsException
import com.sec.domain.model.TenantNotFoundException
import com.sec.domain.model.TenantSuspendedException
import com.sec.domain.model.TenantValidationException
import com.sec.domain.model.WorkflowNotFoundException
import com.sec.domain.model.WorkflowValidationException
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.install
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.response.respond
import org.slf4j.LoggerFactory

fun Application.configureGlobalErrorHandling() {
    val logger = LoggerFactory.getLogger("GlobalErrorHandling")

    install(StatusPages) {
        exception<WorkflowNotFoundException> { call, cause ->
            call.respond(
                HttpStatusCode.NotFound,
                ErrorResponse("WORKFLOW_NOT_FOUND", cause.message ?: "Workflow not found")
            )
        }
        exception<ExecutionNotFoundException> { call, cause ->
            call.respond(
                HttpStatusCode.NotFound,
                ErrorResponse("EXECUTION_NOT_FOUND", cause.message ?: "Execution not found")
            )
        }
        exception<InvalidExecutionStateException> { call, cause ->
            call.respond(
                HttpStatusCode.Conflict,
                ErrorResponse("INVALID_EXECUTION_STATE", cause.message ?: "Invalid execution state")
            )
        }
        exception<OptimisticLockException> { call, cause ->
            call.respond(
                HttpStatusCode.Conflict,
                ErrorResponse("OPTIMISTIC_LOCK_CONFLICT", cause.message ?: "Concurrent execution modification")
            )
        }
        exception<WorkflowValidationException> { call, cause ->
            call.respond(
                HttpStatusCode.BadRequest,
                ErrorResponse("WORKFLOW_VALIDATION_ERROR", cause.message ?: "Validation error")
            )
        }
        exception<ConditionEvaluationException> { call, cause ->
            call.respond(
                HttpStatusCode.BadRequest,
                ErrorResponse("CONDITION_EVALUATION_ERROR", cause.message ?: "Condition evaluation failed")
            )
        }
        exception<TenantValidationException> { call, cause ->
            call.respond(
                HttpStatusCode.BadRequest,
                ErrorResponse("TENANT_VALIDATION_ERROR", cause.message ?: "Invalid tenant")
            )
        }
        exception<TenantNotFoundException> { call, cause ->
            call.respond(
                HttpStatusCode.NotFound,
                ErrorResponse("TENANT_NOT_FOUND", cause.message ?: "Tenant not found")
            )
        }
        exception<TenantSuspendedException> { call, cause ->
            call.respond(
                HttpStatusCode.Forbidden,
                ErrorResponse("TENANT_SUSPENDED", cause.message ?: "Tenant is suspended")
            )
        }
        exception<TenantAlreadyExistsException> { call, cause ->
            call.respond(
                HttpStatusCode.Conflict,
                ErrorResponse("TENANT_ALREADY_EXISTS", cause.message ?: "Tenant already exists")
            )
        }
        exception<SecurityException> { call, cause ->
            call.respond(
                HttpStatusCode.Forbidden,
                ErrorResponse("FORBIDDEN", cause.message ?: "Forbidden")
            )
        }
        exception<IllegalArgumentException> { call, cause ->
            call.respond(
                HttpStatusCode.BadRequest,
                ErrorResponse("BAD_REQUEST", cause.message ?: "Invalid request")
            )
        }
        exception<Throwable> { call, cause ->
            logger.error("Unhandled exception during request processing: {}", cause.message, cause)
            call.respond(
                HttpStatusCode.InternalServerError,
                ErrorResponse("INTERNAL_ERROR", "An unexpected internal error occurred")
            )
        }
    }
}
