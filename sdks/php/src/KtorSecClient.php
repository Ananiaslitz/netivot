<?php

declare(strict_types=1);

namespace KtorSec\Sdk;

final class KtorSecClient
{
    private string $baseUrl;
    /** @var callable|null */
    private $transport;

    public function __construct(
        string $baseUrl,
        private readonly string $tenantId = 'default',
        private readonly ?string $bearerToken = null,
        private readonly int $timeoutSeconds = 15,
        ?callable $transport = null
    ) {
        $this->baseUrl = rtrim($baseUrl, '/');
        $this->transport = $transport;
    }

    /**
     * @param array<string, mixed> $payload
     * @return array<string, mixed>
     */
    public function startExecution(
        string $workflowName,
        array $payload,
        ?string $idempotencyKey = null,
        ?string $correlationId = null,
        ?string $traceId = null,
        ?string $tenantId = null
    ): array {
        $headers = [
            'Idempotency-Key' => $idempotencyKey ?? self::uuidV4(),
            'X-Correlation-Id' => $correlationId ?? self::uuidV4(),
            'X-Tenant-Id' => $tenantId ?? $this->tenantId,
        ];
        if ($traceId !== null && $traceId !== '') {
            $headers['X-Trace-Id'] = $traceId;
        }
        return $this->requestJson(
            'POST',
            '/v1/workflows/' . rawurlencode($workflowName) . '/executions',
            $payload,
            $headers
        );
    }

    /**
     * @param array<string, mixed> $data
     * @return array<string, mixed>
     */
    public function resumeExecution(
        string $correlationId,
        string $event,
        array $data = [],
        ?string $idempotencyKey = null,
        ?string $tenantId = null
    ): array {
        $headers = [
            'Idempotency-Key' => $idempotencyKey ?? self::uuidV4(),
            'X-Tenant-Id' => $tenantId ?? $this->tenantId,
        ];
        return $this->requestJson(
            'POST',
            '/v1/workflows/resume/' . rawurlencode($correlationId),
            ['event' => $event, 'data' => (object) $data],
            $headers
        );
    }

    /**
     * @return array<string, mixed>
     */
    public function getExecution(string $executionId): array
    {
        return $this->requestJson(
            'GET',
            '/v1/executions/' . rawurlencode($executionId),
            null,
            ['X-Tenant-Id' => $this->tenantId]
        );
    }

    /**
     * @return array<int, array<string, mixed>>
     */
    public function listWorkflows(): array
    {
        return $this->requestJson('GET', '/v1/workflows');
    }

    /**
     * @return array<string, mixed>
     */
    public function forceCompensate(string $executionId, string $reason = 'Manual compensation'): array
    {
        return $this->requestJson(
            'POST',
            '/v1/admin/executions/' . rawurlencode($executionId) . '/compensate',
            ['reason' => $reason]
        );
    }

    /**
     * @return array<string, mixed>
     */
    public function retryExecution(string $executionId): array
    {
        return $this->requestJson(
            'POST',
            '/v1/admin/executions/' . rawurlencode($executionId) . '/retry'
        );
    }

    /**
     * @return array<int, array<string, mixed>>
     */
    public function listTenants(): array
    {
        return $this->requestJson('GET', '/v1/admin/tenants');
    }

    /**
     * @param array<string, mixed> $metadata
     * @return array<string, mixed>
     */
    public function createTenant(string $id, string $name, array $metadata = []): array
    {
        return $this->requestJson(
            'POST',
            '/v1/admin/tenants',
            ['id' => $id, 'name' => $name, 'metadata' => (object) $metadata]
        );
    }

    /**
     * @return array<string, mixed>
     */
    public function updateTenantStatus(string $tenantId, string $status): array
    {
        return $this->requestJson(
            'PATCH',
            '/v1/admin/tenants/' . rawurlencode($tenantId) . '/status',
            ['status' => $status]
        );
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

        $url = $this->baseUrl . $path;
        [$statusCode, $rawBody] = $this->transport !== null
            ? ($this->transport)($method, $url, $headers, $jsonBody)
            : $this->curlExecute($method, $url, $headers, $jsonBody);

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

    /**
     * @param array<string, string> $headers
     * @return array{0: int, 1: string}
     */
    private function curlExecute(string $method, string $url, array $headers, ?string $jsonBody): array
    {
        $ch = curl_init($url);
        if ($ch === false) {
            throw new KtorSecException(0, 'CURL_INIT_FAILED', 'Failed to initialize cURL');
        }
        $headerLines = [];
        foreach ($headers as $k => $v) {
            $headerLines[] = "{$k}: {$v}";
        }
        curl_setopt_array($ch, [
            CURLOPT_CUSTOMREQUEST => $method,
            CURLOPT_RETURNTRANSFER => true,
            CURLOPT_TIMEOUT => $this->timeoutSeconds,
            CURLOPT_HTTPHEADER => $headerLines,
        ]);
        if ($jsonBody !== null) {
            curl_setopt($ch, CURLOPT_POSTFIELDS, $jsonBody);
        }
        $rawBody = curl_exec($ch);
        if ($rawBody === false) {
            $err = curl_error($ch);
            curl_close($ch);
            throw new KtorSecException(0, 'NETWORK_ERROR', $err);
        }
        $statusCode = (int) curl_getinfo($ch, CURLINFO_HTTP_CODE);
        curl_close($ch);
        return [$statusCode, (string) $rawBody];
    }

    private static function uuidV4(): string
    {
        $bytes = random_bytes(16);
        $bytes[6] = chr((ord($bytes[6]) & 0x0f) | 0x40);
        $bytes[8] = chr((ord($bytes[8]) & 0x3f) | 0x80);
        return vsprintf('%s%s-%s-%s-%s-%s%s%s', str_split(bin2hex($bytes), 4));
    }
}
