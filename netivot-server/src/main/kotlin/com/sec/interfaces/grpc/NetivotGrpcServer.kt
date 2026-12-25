package com.sec.interfaces.grpc

import com.sec.application.usecase.ResumeAsyncWorkflowUseCase
import com.sec.application.usecase.StartWorkflowUseCase
import com.sec.contracts.ExecutionDetailsResponse
import com.sec.domain.model.ExecutionNotFoundException
import com.sec.domain.model.InvalidExecutionStateException
import com.sec.domain.model.OptimisticLockException
import com.sec.domain.model.WorkflowNotFoundException
import com.sec.domain.port.ExecutionRepository
import com.sec.domain.port.TaskQueueRepository
import com.sec.infrastructure.security.AuthConfig
import com.sec.infrastructure.security.AuthPrincipal
import com.sec.infrastructure.security.JwksKeyProvider
import com.sec.infrastructure.security.JwtVerifier
import com.sec.infrastructure.security.SecRole
import com.sec.interfaces.rest.toResponse
import com.sec.interfaces.rest.toSnapshotResponse
import io.grpc.BindableService
import io.grpc.Context
import io.grpc.Contexts
import io.grpc.Metadata
import io.grpc.MethodDescriptor
import io.grpc.Server
import io.grpc.ServerBuilder
import io.grpc.ServerCall
import io.grpc.ServerCallHandler
import io.grpc.ServerInterceptor
import io.grpc.ServerInterceptors
import io.grpc.ServerServiceDefinition
import io.grpc.Status
import io.grpc.protobuf.services.HealthStatusManager
import io.grpc.stub.ServerCalls
import io.grpc.health.v1.HealthCheckResponse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.slf4j.LoggerFactory
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.TimeUnit

@Serializable
data class GrpcStartRequest(
    val workflowName: String,
    val idempotencyKey: String,
    val correlationId: String? = null,
    val tenantId: String = "default",
    val traceId: String? = null,
    val payload: JsonObject = JsonObject(emptyMap())
)

@Serializable
data class GrpcResumeRequest(
    val correlationId: String,
    val event: String,
    val tenantId: String = "default",
    val idempotencyKey: String? = null,
    val data: JsonObject = JsonObject(emptyMap())
)

@Serializable
data class GrpcGetExecutionRequest(
    val executionId: String,
    val tenantId: String? = null
)

@Serializable
data class GrpcPollTaskRequest(
    val queueName: String,
    val workerId: String,
    val tenantId: String = "default",
    val leaseMs: Long = 30_000L
)

@Serializable
data class GrpcTaskTokenRequest(
    val taskId: String,
    val taskToken: String,
    val leaseMs: Long = 30_000L,
    val result: JsonObject = JsonObject(emptyMap()),
    val errorMessage: String? = null
)

class NetivotGrpcService(
    private val startWorkflowUseCase: StartWorkflowUseCase,
    private val resumeAsyncWorkflowUseCase: ResumeAsyncWorkflowUseCase,
    private val executionRepository: ExecutionRepository,
    private val json: Json = Json { ignoreUnknownKeys = true; encodeDefaults = true },
    maxConcurrentRpcs: Int = 64,
    private val taskQueueRepository: TaskQueueRepository? = null
) : BindableService {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val rpcSemaphore = Semaphore(maxConcurrentRpcs)

    private fun mapGrpcError(e: Exception): io.grpc.StatusRuntimeException {
        val status = when (e) {
            is CancellationException -> Status.CANCELLED
            is ExecutionNotFoundException, is WorkflowNotFoundException -> Status.NOT_FOUND
            is InvalidExecutionStateException -> Status.FAILED_PRECONDITION
            is OptimisticLockException -> Status.ABORTED
            is SecurityException -> Status.PERMISSION_DENIED
            is IllegalArgumentException -> Status.INVALID_ARGUMENT
            else -> Status.INTERNAL
        }
        return status.withDescription(e.message).asRuntimeException()
    }

    private fun resolveEffectiveTenant(requested: String?, principal: AuthPrincipal?): String {
        val cleanReq = requested?.trim()?.takeIf { it.isNotEmpty() }
        if (principal != null) {
            if (cleanReq != null && cleanReq != principal.tenantId) {
                throw SecurityException("Tenant mismatch: token tenant '${principal.tenantId}' does not match request tenant '$cleanReq'")
            }
            return principal.tenantId
        }
        return cleanReq ?: "default"
    }

    fun shutdownScope() {
        scope.cancel()
    }

    override fun bindService(): ServerServiceDefinition {
        return ServerServiceDefinition.builder(SERVICE_NAME)
            .addMethod(
                START_METHOD,
                ServerCalls.asyncUnaryCall { raw, observer ->
                    if (!rpcSemaphore.tryAcquire()) {
                        observer.onError(Status.RESOURCE_EXHAUSTED.withDescription("Too many concurrent gRPC requests").asRuntimeException())
                        return@asyncUnaryCall
                    }
                    val principal = AUTH_PRINCIPAL_CTX_KEY.get()
                    scope.launch {
                        try {
                            if (principal != null && SecRole.SEC_EXECUTOR !in principal.roles && SecRole.SEC_ADMIN !in principal.roles) {
                                throw SecurityException("Insufficient role for StartExecution")
                            }
                            val req = json.decodeFromString(GrpcStartRequest.serializer(), raw)
                            val tenantId = resolveEffectiveTenant(req.tenantId, principal)
                            val result = startWorkflowUseCase.execute(
                                workflowName = req.workflowName,
                                idempotencyKey = req.idempotencyKey,
                                correlationId = req.correlationId,
                                initialPayload = req.payload,
                                traceId = req.traceId,
                                tenantId = tenantId
                            )
                            observer.onNext(
                                json.encodeToString(
                                    com.sec.contracts.ExecutionSnapshotResponse.serializer(),
                                    result.execution.toSnapshotResponse()
                                )
                            )
                            observer.onCompleted()
                        } catch (e: Exception) {
                            observer.onError(mapGrpcError(e))
                        } finally {
                            rpcSemaphore.release()
                        }
                    }
                }
            )
            .addMethod(
                RESUME_METHOD,
                ServerCalls.asyncUnaryCall { raw, observer ->
                    if (!rpcSemaphore.tryAcquire()) {
                        observer.onError(Status.RESOURCE_EXHAUSTED.withDescription("Too many concurrent gRPC requests").asRuntimeException())
                        return@asyncUnaryCall
                    }
                    val principal = AUTH_PRINCIPAL_CTX_KEY.get()
                    scope.launch {
                        try {
                            if (principal != null && SecRole.SEC_EXECUTOR !in principal.roles && SecRole.SEC_ADMIN !in principal.roles) {
                                throw SecurityException("Insufficient role for ResumeExecution")
                            }
                            val req = json.decodeFromString(GrpcResumeRequest.serializer(), raw)
                            val tenantId = resolveEffectiveTenant(req.tenantId, principal)
                            val exec = resumeAsyncWorkflowUseCase.execute(
                                correlationId = req.correlationId,
                                event = req.event,
                                data = req.data,
                                idempotencyKey = req.idempotencyKey,
                                tenantId = tenantId
                            )
                            observer.onNext(
                                json.encodeToString(
                                    com.sec.contracts.ExecutionSnapshotResponse.serializer(),
                                    exec.toSnapshotResponse()
                                )
                            )
                            observer.onCompleted()
                        } catch (e: Exception) {
                            observer.onError(mapGrpcError(e))
                        } finally {
                            rpcSemaphore.release()
                        }
                    }
                }
            )
            .addMethod(
                GET_METHOD,
                ServerCalls.asyncUnaryCall { raw, observer ->
                    if (!rpcSemaphore.tryAcquire()) {
                        observer.onError(Status.RESOURCE_EXHAUSTED.withDescription("Too many concurrent gRPC requests").asRuntimeException())
                        return@asyncUnaryCall
                    }
                    val principal = AUTH_PRINCIPAL_CTX_KEY.get()
                    scope.launch {
                        try {
                            if (principal != null &&
                                SecRole.SEC_VIEWER !in principal.roles &&
                                SecRole.SEC_EXECUTOR !in principal.roles &&
                                SecRole.SEC_ADMIN !in principal.roles
                            ) {
                                throw SecurityException("Insufficient role for GetExecution")
                            }
                            val req = json.decodeFromString(GrpcGetExecutionRequest.serializer(), raw)
                            val tenantId = resolveEffectiveTenant(req.tenantId, principal)
                            val id = UUID.fromString(req.executionId)
                            val exec = executionRepository.findById(id)
                                ?: throw ExecutionNotFoundException("Execution '$id' not found")
                            if (exec.tenantId != tenantId) {
                                throw ExecutionNotFoundException("Execution '$id' not found")
                            }
                            val events = executionRepository.findEvents(id)
                            val details = ExecutionDetailsResponse(
                                execution = exec.toSnapshotResponse(),
                                events = events.map { it.toResponse() }
                            )
                            observer.onNext(json.encodeToString(ExecutionDetailsResponse.serializer(), details))
                            observer.onCompleted()
                        } catch (e: Exception) {
                            observer.onError(mapGrpcError(e))
                        } finally {
                            rpcSemaphore.release()
                        }
                    }
                }
            )
            .addMethod(
                POLL_TASK_METHOD,
                ServerCalls.asyncUnaryCall { raw, observer ->
                    if (!rpcSemaphore.tryAcquire()) {
                        observer.onError(Status.RESOURCE_EXHAUSTED.withDescription("Too many concurrent gRPC requests").asRuntimeException())
                        return@asyncUnaryCall
                    }
                    val principal = AUTH_PRINCIPAL_CTX_KEY.get()
                    scope.launch {
                        try {
                            if (principal != null && SecRole.SEC_EXECUTOR !in principal.roles && SecRole.SEC_ADMIN !in principal.roles) {
                                throw SecurityException("Insufficient role for PollTask")
                            }
                            val repo = taskQueueRepository ?: throw IllegalStateException("TaskQueueRepository not configured")
                            val req = json.decodeFromString(GrpcPollTaskRequest.serializer(), raw)
                            val tenantId = resolveEffectiveTenant(req.tenantId, principal)
                            val task = repo.poll(tenantId, req.queueName, req.workerId, req.leaseMs)
                            val payload = if (task == null) {
                                """{"found":false}"""
                            } else {
                                json.encodeToString(
                                    com.sec.interfaces.rest.PollTaskHttpResponse.serializer(),
                                    com.sec.interfaces.rest.PollTaskHttpResponse(
                                        found = true,
                                        taskId = task.id.toString(),
                                        taskToken = task.taskToken.toString(),
                                        executionId = task.executionId.toString(),
                                        stateName = task.stateName,
                                        payload = task.payload
                                    )
                                )
                            }
                            observer.onNext(payload)
                            observer.onCompleted()
                        } catch (e: Exception) {
                            observer.onError(mapGrpcError(e))
                        } finally {
                            rpcSemaphore.release()
                        }
                    }
                }
            )
            .addMethod(
                HEARTBEAT_TASK_METHOD,
                ServerCalls.asyncUnaryCall { raw, observer ->
                    if (!rpcSemaphore.tryAcquire()) {
                        observer.onError(Status.RESOURCE_EXHAUSTED.withDescription("Too many concurrent gRPC requests").asRuntimeException())
                        return@asyncUnaryCall
                    }
                    val principal = AUTH_PRINCIPAL_CTX_KEY.get()
                    scope.launch {
                        try {
                            if (principal != null && SecRole.SEC_EXECUTOR !in principal.roles && SecRole.SEC_ADMIN !in principal.roles) {
                                throw SecurityException("Insufficient role for HeartbeatTask")
                            }
                            val repo = taskQueueRepository ?: throw IllegalStateException("TaskQueueRepository not configured")
                            val req = json.decodeFromString(GrpcTaskTokenRequest.serializer(), raw)
                            val taskId = UUID.fromString(req.taskId)
                            if (principal != null) {
                                val existing = repo.findById(taskId)
                                if (existing != null && existing.tenantId != principal.tenantId) {
                                    throw SecurityException("Tenant mismatch for task '$taskId'")
                                }
                            }
                            val renewed = repo.heartbeat(taskId, UUID.fromString(req.taskToken), req.leaseMs)
                            observer.onNext("""{"renewed":$renewed}""")
                            observer.onCompleted()
                        } catch (e: Exception) {
                            observer.onError(mapGrpcError(e))
                        } finally {
                            rpcSemaphore.release()
                        }
                    }
                }
            )
            .addMethod(
                COMPLETE_TASK_METHOD,
                ServerCalls.asyncUnaryCall { raw, observer ->
                    if (!rpcSemaphore.tryAcquire()) {
                        observer.onError(Status.RESOURCE_EXHAUSTED.withDescription("Too many concurrent gRPC requests").asRuntimeException())
                        return@asyncUnaryCall
                    }
                    val principal = AUTH_PRINCIPAL_CTX_KEY.get()
                    scope.launch {
                        try {
                            if (principal != null && SecRole.SEC_EXECUTOR !in principal.roles && SecRole.SEC_ADMIN !in principal.roles) {
                                throw SecurityException("Insufficient role for CompleteTask")
                            }
                            val repo = taskQueueRepository ?: throw IllegalStateException("TaskQueueRepository not configured")
                            val req = json.decodeFromString(GrpcTaskTokenRequest.serializer(), raw)
                            val taskId = UUID.fromString(req.taskId)
                            val token = UUID.fromString(req.taskToken)
                            if (principal != null) {
                                val existing = repo.findById(taskId)
                                if (existing != null && existing.tenantId != principal.tenantId) {
                                    throw SecurityException("Tenant mismatch for task '$taskId'")
                                }
                            }
                            val task = repo.complete(taskId, token)
                                ?: throw InvalidExecutionStateException("Task '$taskId' lease expired or token invalid")
                            val exec = executionRepository.findById(task.executionId)
                                ?: throw ExecutionNotFoundException("Execution '${task.executionId}' not found")
                            val updated = resumeAsyncWorkflowUseCase.execute(
                                correlationId = exec.correlationId,
                                event = "TASK_COMPLETED",
                                data = req.result,
                                idempotencyKey = "task-complete:$taskId:$token",
                                tenantId = task.tenantId
                            )
                            observer.onNext(json.encodeToString(com.sec.contracts.ExecutionSnapshotResponse.serializer(), updated.toSnapshotResponse()))
                            observer.onCompleted()
                        } catch (e: Exception) {
                            observer.onError(mapGrpcError(e))
                        } finally {
                            rpcSemaphore.release()
                        }
                    }
                }
            )
            .addMethod(
                FAIL_TASK_METHOD,
                ServerCalls.asyncUnaryCall { raw, observer ->
                    if (!rpcSemaphore.tryAcquire()) {
                        observer.onError(Status.RESOURCE_EXHAUSTED.withDescription("Too many concurrent gRPC requests").asRuntimeException())
                        return@asyncUnaryCall
                    }
                    val principal = AUTH_PRINCIPAL_CTX_KEY.get()
                    scope.launch {
                        try {
                            if (principal != null && SecRole.SEC_EXECUTOR !in principal.roles && SecRole.SEC_ADMIN !in principal.roles) {
                                throw SecurityException("Insufficient role for FailTask")
                            }
                            val repo = taskQueueRepository ?: throw IllegalStateException("TaskQueueRepository not configured")
                            val req = json.decodeFromString(GrpcTaskTokenRequest.serializer(), raw)
                            val taskId = UUID.fromString(req.taskId)
                            val token = UUID.fromString(req.taskToken)
                            if (principal != null) {
                                val existing = repo.findById(taskId)
                                if (existing != null && existing.tenantId != principal.tenantId) {
                                    throw SecurityException("Tenant mismatch for task '$taskId'")
                                }
                            }
                            val task = repo.fail(taskId, token)
                                ?: throw InvalidExecutionStateException("Task '$taskId' lease expired or token invalid")
                            val exec = executionRepository.findById(task.executionId)
                                ?: throw ExecutionNotFoundException("Execution '${task.executionId}' not found")
                            val errData = kotlinx.serialization.json.buildJsonObject {
                                put("error", kotlinx.serialization.json.JsonPrimitive(req.errorMessage ?: "Worker task failed"))
                            }
                            val updated = resumeAsyncWorkflowUseCase.execute(
                                correlationId = exec.correlationId,
                                event = "TASK_FAILED",
                                data = errData,
                                idempotencyKey = "task-fail:$taskId:$token",
                                tenantId = task.tenantId
                            )
                            observer.onNext(json.encodeToString(com.sec.contracts.ExecutionSnapshotResponse.serializer(), updated.toSnapshotResponse()))
                            observer.onCompleted()
                        } catch (e: Exception) {
                            observer.onError(mapGrpcError(e))
                        } finally {
                            rpcSemaphore.release()
                        }
                    }
                }
            )
            .build()
    }

    companion object {
        const val SERVICE_NAME = "netivot.v1.SagaCoordinatorService"
        val AUTH_PRINCIPAL_CTX_KEY: Context.Key<AuthPrincipal?> = Context.key("netivot-auth-principal")

        private val UTF8_MARSHALLER = object : MethodDescriptor.Marshaller<String> {
            override fun stream(value: String): InputStream =
                ByteArrayInputStream(value.toByteArray(StandardCharsets.UTF_8))

            override fun parse(stream: InputStream): String =
                stream.bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
        }

        val START_METHOD: MethodDescriptor<String, String> = MethodDescriptor.newBuilder<String, String>()
            .setType(MethodDescriptor.MethodType.UNARY)
            .setFullMethodName(MethodDescriptor.generateFullMethodName(SERVICE_NAME, "StartExecution"))
            .setRequestMarshaller(UTF8_MARSHALLER)
            .setResponseMarshaller(UTF8_MARSHALLER)
            .build()

        val RESUME_METHOD: MethodDescriptor<String, String> = MethodDescriptor.newBuilder<String, String>()
            .setType(MethodDescriptor.MethodType.UNARY)
            .setFullMethodName(MethodDescriptor.generateFullMethodName(SERVICE_NAME, "ResumeExecution"))
            .setRequestMarshaller(UTF8_MARSHALLER)
            .setResponseMarshaller(UTF8_MARSHALLER)
            .build()

        val GET_METHOD: MethodDescriptor<String, String> = MethodDescriptor.newBuilder<String, String>()
            .setType(MethodDescriptor.MethodType.UNARY)
            .setFullMethodName(MethodDescriptor.generateFullMethodName(SERVICE_NAME, "GetExecution"))
            .setRequestMarshaller(UTF8_MARSHALLER)
            .setResponseMarshaller(UTF8_MARSHALLER)
            .build()

        val POLL_TASK_METHOD: MethodDescriptor<String, String> = MethodDescriptor.newBuilder<String, String>()
            .setType(MethodDescriptor.MethodType.UNARY)
            .setFullMethodName(MethodDescriptor.generateFullMethodName(SERVICE_NAME, "PollTask"))
            .setRequestMarshaller(UTF8_MARSHALLER)
            .setResponseMarshaller(UTF8_MARSHALLER)
            .build()

        val HEARTBEAT_TASK_METHOD: MethodDescriptor<String, String> = MethodDescriptor.newBuilder<String, String>()
            .setType(MethodDescriptor.MethodType.UNARY)
            .setFullMethodName(MethodDescriptor.generateFullMethodName(SERVICE_NAME, "HeartbeatTask"))
            .setRequestMarshaller(UTF8_MARSHALLER)
            .setResponseMarshaller(UTF8_MARSHALLER)
            .build()

        val COMPLETE_TASK_METHOD: MethodDescriptor<String, String> = MethodDescriptor.newBuilder<String, String>()
            .setType(MethodDescriptor.MethodType.UNARY)
            .setFullMethodName(MethodDescriptor.generateFullMethodName(SERVICE_NAME, "CompleteTask"))
            .setRequestMarshaller(UTF8_MARSHALLER)
            .setResponseMarshaller(UTF8_MARSHALLER)
            .build()

        val FAIL_TASK_METHOD: MethodDescriptor<String, String> = MethodDescriptor.newBuilder<String, String>()
            .setType(MethodDescriptor.MethodType.UNARY)
            .setFullMethodName(MethodDescriptor.generateFullMethodName(SERVICE_NAME, "FailTask"))
            .setRequestMarshaller(UTF8_MARSHALLER)
            .setResponseMarshaller(UTF8_MARSHALLER)
            .build()
    }
}

class NetivotGrpcServer(
    private val port: Int,
    private val service: NetivotGrpcService,
    private val authConfig: AuthConfig? = null
) {
    private val logger = LoggerFactory.getLogger(NetivotGrpcServer::class.java)
    private val healthManager = HealthStatusManager()
    private var server: Server? = null

    fun start(): Int {
        val jwksProvider = authConfig?.takeIf { it.enabled }?.jwksUrl?.let { JwksKeyProvider(jwksUrl = it) }
        val serviceDef = if (authConfig?.enabled == true) {
            ServerInterceptors.intercept(service, JwtAuthServerInterceptor(authConfig, jwksProvider))
        } else {
            service.bindService()
        }
        val srv = ServerBuilder.forPort(port)
            .addService(serviceDef)
            .addService(healthManager.healthService)
            .build()
            .start()
        server = srv
        healthManager.setStatus("", HealthCheckResponse.ServingStatus.SERVING)
        healthManager.setStatus(NetivotGrpcService.SERVICE_NAME, HealthCheckResponse.ServingStatus.SERVING)
        logger.info("Netivot gRPC server listening on port {} authEnabled={}", srv.port, authConfig?.enabled == true)
        return srv.port
    }

    fun stop() {
        healthManager.enterTerminalState()
        val srv = server
        if (srv != null) {
            srv.shutdown()
            if (!srv.awaitTermination(5, TimeUnit.SECONDS)) {
                srv.shutdownNow()
            }
        }
        service.shutdownScope()
        server = null
    }
}

private class JwtAuthServerInterceptor(
    private val authConfig: AuthConfig,
    private val jwksProvider: JwksKeyProvider?
) : ServerInterceptor {
    private val authHeaderKey = Metadata.Key.of("authorization", Metadata.ASCII_STRING_MARSHALLER)

    override fun <ReqT, RespT> interceptCall(
        call: ServerCall<ReqT, RespT>,
        headers: Metadata,
        next: ServerCallHandler<ReqT, RespT>
    ): ServerCall.Listener<ReqT> {
        val raw = headers.get(authHeaderKey)
        val token = raw?.removePrefix("Bearer ")?.trim()?.takeIf {
            raw.startsWith("Bearer ", ignoreCase = true) && it.isNotEmpty()
        }
        if (token == null) {
            call.close(Status.UNAUTHENTICATED.withDescription("Missing Bearer token"), Metadata())
            return object : ServerCall.Listener<ReqT>() {}
        }
        val principal = JwtVerifier.verify(
            token = token,
            secret = if (jwksProvider == null) authConfig.jwtSecret else null,
            jwksProvider = jwksProvider,
            expectedIssuer = authConfig.issuer,
            expectedAudience = authConfig.audience
        )
        if (principal == null) {
            call.close(Status.UNAUTHENTICATED.withDescription("Invalid or expired token"), Metadata())
            return object : ServerCall.Listener<ReqT>() {}
        }
        val ctx = Context.current().withValue(NetivotGrpcService.AUTH_PRINCIPAL_CTX_KEY, principal)
        return Contexts.interceptCall(ctx, call, headers, next)
    }
}
