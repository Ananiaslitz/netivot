package com.sec.interfaces.grpc

import com.sec.application.usecase.ResumeAsyncWorkflowUseCase
import com.sec.application.usecase.StartWorkflowUseCase
import com.sec.contracts.ExecutionDetailsResponse
import com.sec.domain.model.ExecutionNotFoundException
import com.sec.domain.model.InvalidExecutionStateException
import com.sec.domain.model.OptimisticLockException
import com.sec.domain.model.WorkflowNotFoundException
import com.sec.domain.port.ExecutionRepository
import com.sec.interfaces.rest.toResponse
import com.sec.interfaces.rest.toSnapshotResponse
import io.grpc.BindableService
import io.grpc.MethodDescriptor
import io.grpc.Server
import io.grpc.ServerBuilder
import io.grpc.ServerServiceDefinition
import io.grpc.Status
import io.grpc.protobuf.services.HealthStatusManager
import io.grpc.stub.ServerCalls
import io.grpc.health.v1.HealthCheckResponse
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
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

class NetivotGrpcService(
    private val startWorkflowUseCase: StartWorkflowUseCase,
    private val resumeAsyncWorkflowUseCase: ResumeAsyncWorkflowUseCase,
    private val executionRepository: ExecutionRepository,
    private val json: Json = Json { ignoreUnknownKeys = true; encodeDefaults = true },
    maxConcurrentRpcs: Int = 64
) : BindableService {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val rpcSemaphore = Semaphore(maxConcurrentRpcs)

    private fun mapGrpcError(e: Exception): io.grpc.StatusRuntimeException {
        val status = when (e) {
            is ExecutionNotFoundException, is WorkflowNotFoundException -> Status.NOT_FOUND
            is InvalidExecutionStateException -> Status.FAILED_PRECONDITION
            is OptimisticLockException -> Status.ABORTED
            is SecurityException -> Status.PERMISSION_DENIED
            is IllegalArgumentException -> Status.INVALID_ARGUMENT
            else -> Status.INTERNAL
        }
        return status.withDescription(e.message).asRuntimeException()
    }

    fun shutdownScope() {
        scope.cancel()
    }

    override fun bindService(): ServerServiceDefinition {
        return ServerServiceDefinition.builder(SERVICE_NAME)
            .addMethod(
                START_METHOD,
                ServerCalls.asyncUnaryCall { raw, observer ->
                    scope.launch {
                        try {
                            rpcSemaphore.withPermit {
                                val req = json.decodeFromString(GrpcStartRequest.serializer(), raw)
                                val result = startWorkflowUseCase.execute(
                                    workflowName = req.workflowName,
                                    idempotencyKey = req.idempotencyKey,
                                    correlationId = req.correlationId,
                                    initialPayload = req.payload,
                                    traceId = req.traceId,
                                    tenantId = req.tenantId
                                )
                                observer.onNext(
                                    json.encodeToString(
                                        com.sec.contracts.ExecutionSnapshotResponse.serializer(),
                                        result.execution.toSnapshotResponse()
                                    )
                                )
                                observer.onCompleted()
                            }
                        } catch (e: Exception) {
                            observer.onError(mapGrpcError(e))
                        }
                    }
                }
            )
            .addMethod(
                RESUME_METHOD,
                ServerCalls.asyncUnaryCall { raw, observer ->
                    scope.launch {
                        try {
                            rpcSemaphore.withPermit {
                                val req = json.decodeFromString(GrpcResumeRequest.serializer(), raw)
                                val exec = resumeAsyncWorkflowUseCase.execute(
                                    correlationId = req.correlationId,
                                    event = req.event,
                                    data = req.data,
                                    idempotencyKey = req.idempotencyKey,
                                    tenantId = req.tenantId
                                )
                                observer.onNext(
                                    json.encodeToString(
                                        com.sec.contracts.ExecutionSnapshotResponse.serializer(),
                                        exec.toSnapshotResponse()
                                    )
                                )
                                observer.onCompleted()
                            }
                        } catch (e: Exception) {
                            observer.onError(mapGrpcError(e))
                        }
                    }
                }
            )
            .addMethod(
                GET_METHOD,
                ServerCalls.asyncUnaryCall { raw, observer ->
                    scope.launch {
                        try {
                            rpcSemaphore.withPermit {
                                val req = json.decodeFromString(GrpcGetExecutionRequest.serializer(), raw)
                                val id = UUID.fromString(req.executionId)
                                val exec = executionRepository.findById(id)
                                    ?: throw ExecutionNotFoundException("Execution '$id' not found")
                                if (req.tenantId != null && exec.tenantId != req.tenantId) {
                                    throw ExecutionNotFoundException("Execution '$id' not found")
                                }
                                val events = executionRepository.findEvents(id)
                                val details = ExecutionDetailsResponse(
                                    execution = exec.toSnapshotResponse(),
                                    events = events.map { it.toResponse() }
                                )
                                observer.onNext(json.encodeToString(ExecutionDetailsResponse.serializer(), details))
                                observer.onCompleted()
                            }
                        } catch (e: Exception) {
                            observer.onError(mapGrpcError(e))
                        }
                    }
                }
            )
            .build()
    }

    companion object {
        const val SERVICE_NAME = "netivot.v1.SagaCoordinatorService"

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
    }
}

class NetivotGrpcServer(
    private val port: Int,
    private val service: NetivotGrpcService
) {
    private val logger = LoggerFactory.getLogger(NetivotGrpcServer::class.java)
    private val healthManager = HealthStatusManager()
    private var server: Server? = null

    fun start(): Int {
        val srv = ServerBuilder.forPort(port)
            .addService(service)
            .addService(healthManager.healthService)
            .build()
            .start()
        server = srv
        healthManager.setStatus("", HealthCheckResponse.ServingStatus.SERVING)
        healthManager.setStatus(NetivotGrpcService.SERVICE_NAME, HealthCheckResponse.ServingStatus.SERVING)
        logger.info("Netivot gRPC server listening on port {}", srv.port)
        return srv.port
    }

    fun stop() {
        healthManager.enterTerminalState()
        server?.shutdown()?.awaitTermination(5, TimeUnit.SECONDS)
        service.shutdownScope()
        server = null
    }
}
