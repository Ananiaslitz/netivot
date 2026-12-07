<?php

declare(strict_types=1);

namespace KtorSec\Sdk;

use KtorSec\Sdk\Enum\TenantStatus;
use KtorSec\Sdk\Exception\KtorSecException;
use KtorSec\Sdk\Model\ExecutionDetails;
use KtorSec\Sdk\Model\ExecutionSnapshot;
use KtorSec\Sdk\Model\Tenant;
use KtorSec\Sdk\Model\WorkflowSummary;
use KtorSec\Sdk\Transport\CurlTransport;
use KtorSec\Sdk\Transport\HttpTransportInterface;

final class KtorSecClient
{
    private readonly string $baseUrl;
    private readonly HttpTransportInterface $transport;

    public function __construct(
        string $baseUrl,
        private readonly string $tenantId = 'default',
        private readonly ?string $bearerToken = null,
        int $timeoutSeconds = 15,
        ?HttpTransportInterface $transport = null,
    ) {
        $this->baseUrl = rtrim($baseUrl, '/');
        $this->transport = $transport ?? new CurlTransport($timeoutSeconds);
    }

    /**
     * @param array<string, mixed> $payload
     */
    public function startExecution(
        string $workflowName,
        array $payload,
        ?string $idempotencyKey = null,
        ?string $correlationId = null,
        ?string $traceId = null,
        ?string $tenantId = null,
    ): ExecutionSnapshot {
        $headers = [
            'Idempotency-Key' => $idempotencyKey ?? self::uuidV4(),
            'X-Correlation-Id' => $correlationId ?? self::uuidV4(),
            'X-Tenant-Id' => $tenantId ?? $this->tenantId,
        ];
        if ($traceId !== null && $traceId !== '') {
            $headers['X-Trace-Id'] = $traceId;
        }

        $data = $this->requestJson(
            'POST',
            '/v1/workflows/' . rawurlencode($workflowName) . '/executions',
            $payload,
            $headers
        );
        return ExecutionSnapshot::fromArray($data);
    }

    /**
     * @param array<string, mixed> $data
     */
    public function resumeExecution(
        string $correlationId,
        string $event,
        array $data = [],
        ?string $idempotencyKey = null,
        ?string $tenantId = null,
    ): ExecutionSnapshot {
        $headers = [
            'Idempotency-Key' => $idempotencyKey ?? self::uuidV4(),
            'X-Tenant-Id' => $tenantId ?? $this->tenantId,
        ];

        $decoded = $this->requestJson(
            'POST',
            '/v1/workflows/resume/' . rawurlencode($correlationId),
            ['event' => $event, 'data' => (object) $data],
            $headers
        );
        return ExecutionSnapshot::fromArray($decoded);
    }

    public function getExecution(string $executionId): ExecutionDetails
    {
        $data = $this->requestJson(
            'GET',
            '/v1/executions/' . rawurlencode($executionId),
            null,
            ['X-Tenant-Id' => $this->tenantId]
        );
        return ExecutionDetails::fromArray($data);
    }

    /**
     * @return list<WorkflowSummary>
     */
    public function listWorkflows(): array
    {
        $items = $this->requestJson('GET', '/v1/workflows');
        return array_values(array_map(
            static fn (array $row): WorkflowSummary => WorkflowSummary::fromArray($row),
            array_filter($items, 'is_array')
        ));
    }

    public function forceCompensate(string $executionId, string $reason = 'Manual compensation'): ExecutionSnapshot
    {
        $data = $this->requestJson(
            'POST',
            '/v1/admin/executions/' . rawurlencode($executionId) . '/compensate',
            ['reason' => $reason]
        );
        return ExecutionSnapshot::fromArray($data);
    }

    public function retryExecution(string $executionId): ExecutionSnapshot
    {
        $data = $this->requestJson(
            'POST',
            '/v1/admin/executions/' . rawurlencode($executionId) . '/retry'
        );
        return ExecutionSnapshot::fromArray($data);
    }

    /**
     * @return list<Tenant>
     */
    public function listTenants(): array
    {
        $items = $this->requestJson('GET', '/v1/admin/tenants');
        return array_values(array_map(
            static fn (array $row): Tenant => Tenant::fromArray($row),
            array_filter($items, 'is_array')
        ));
    }

    /**
     * @param array<string, mixed> $metadata
     */
    public function createTenant(string $id, string $name, array $metadata = []): Tenant
    {
        $data = $this->requestJson(
            'POST',
            '/v1/admin/tenants',
            ['id' => $id, 'name' => $name, 'metadata' => (object) $metadata]
        );
        return Tenant::fromArray($data);
    }

    public function updateTenantStatus(string $tenantId, TenantStatus $status): Tenant
    {
        $data = $this->requestJson(
            'PATCH',
            '/v1/admin/tenants/' . rawurlencode($tenantId) . '/status',
            ['status' => $status->value]
        );
        return Tenant::fromArray($data);
    }

    /**
     * @param array<string, mixed>|null $body
     * @param array<string, string> $extraHeaders
     * @return array<mixed>
     */
    private function requestJson(string $method, string $path, ?array $body = null, array $extraHeaders = []): array
    {
        $headers = $extraHeaders;
        $jsonBody = null;
        if ($body !== null) {
            $headers['Content-Type'] = 'application/json';
            $jsonBody = json_encode($body, JSON_THROW_ON_ERROR);
        }
        if ($this->bearerToken !== null && $this->bearerToken !== '') {
            $headers['Authorization'] = 'Bearer ' . $this->bearerToken;
        }

        $resp = $this->transport->send($method, $this->baseUrl . $path, $headers, $jsonBody);
        $statusCode = $resp['statusCode'];
        $rawBody = $resp['body'];

        if ($statusCode < 200 || $statusCode >= 300) {
            $decoded = json_decode($rawBody, true);
            $code = is_array($decoded) && isset($decoded['error']) ? (string) $decoded['error'] : "HTTP_{$statusCode}";
            $msg = is_array($decoded) && isset($decoded['message']) ? (string) $decoded['message'] : $rawBody;
            throw new KtorSecException($statusCode, $code, $msg);
        }

        if ($rawBody === '') {
            return [];
        }
        $decoded = json_decode($rawBody, true, 512, JSON_THROW_ON_ERROR);
        return is_array($decoded) ? $decoded : [];
    }

    private static function uuidV4(): string
    {
        $bytes = random_bytes(16);
        $bytes[6] = chr((ord($bytes[6]) & 0x0f) | 0x40);
        $bytes[8] = chr((ord($bytes[8]) & 0x3f) | 0x80);
        return vsprintf('%s%s-%s-%s-%s-%s%s%s', str_split(bin2hex($bytes), 4));
    }
}
