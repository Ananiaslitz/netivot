package com.sec.domain.model

sealed class DomainException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

class WorkflowValidationException(message: String) : DomainException(message)

class WorkflowDefinitionConflictException(message: String) : DomainException(message)

class WorkflowNotFoundException(message: String) : DomainException(message)

class ExecutionNotFoundException(message: String) : DomainException(message)

class InvalidExecutionStateException(message: String) : DomainException(message)

class OptimisticLockException(message: String) : DomainException(message)

class ConditionEvaluationException(message: String, cause: Throwable? = null) : DomainException(message, cause)

class TenantValidationException(message: String) : DomainException(message)

class TenantNotFoundException(message: String) : DomainException(message)

class TenantSuspendedException(message: String) : DomainException(message)

class TenantAlreadyExistsException(message: String) : DomainException(message)
