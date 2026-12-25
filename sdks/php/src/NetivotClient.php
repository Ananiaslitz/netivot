<?php

declare(strict_types=1);

namespace Netivot\Sdk;

use InvalidArgumentException;
use Netivot\Sdk\Enum\TenantStatus;
use Netivot\Sdk\Exception\NetivotException;
use Netivot\Sdk\Model\ExecutionDetails;
use Netivot\Sdk\Model\ExecutionSnapshot;
use Netivot\Sdk\Model\Tenant;
use Netivot\Sdk\Model\WorkflowSummary;
use Netivot\Sdk\Transport\CurlTransport;
use Netivot\Sdk\Transport\HttpTransportInterface;

final class NetivotClient
{
    private readonly string $baseUrl;
    private readonly string $tenantId;
    private readonly HttpTransportInterface $transport;

    public function __construct(
        string $baseUrl,
        string $tenantId = 'default',
        private readonly ?string $bearerToken = null,
        float $timeoutSeconds = 15.0,
        private readonly int $maxAttempts = 1,
        private readonly int $baseDelayMs = 100,
        private readonly int $maxDelayMs = 2000,
        ?HttpTransportInterface $transport = null,
    ) {
        $this->baseUrl = rtrim(self::requireNonBlank($baseUrl, 'baseUrl'), '/');
        $this->tenantId = self::nonBlankOrDefault($tenantId, 'default');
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
        ?string $traceparent = null,
        ?string $tenantId = null,
    ): ExecutionSnapshot {
        $safeWorkflow = rawurlencode(self::requireNonBlank($workflowName, 'workflowName'));
        $headers = [
            'Idempotency-Key' => self::nonBlankOrDefault($idempotencyKey, self::uuidV4()),
            'X-Correlation-Id' => self::nonBlankOrDefault($correlationId, self::uuidV4()),
            'X-Tenant-Id' => self::nonBlankOrDefault($tenantId, $this->tenantId),
        ];
        if ($traceId !== null && trim($traceId) !== '') {
            $headers['X-Trace-Id'] = $traceId;
        }
        if ($traceparent !== null && trim($traceparent) !== '') {
            $headers['traceparent'] = $traceparent;
        }

        $data = $this->requestJson('POST', "/v1/workflows/{$safeWorkflow}/executions", $payload, $headers);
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
        ?string $traceId = null,
        ?string $traceparent = null,
        ?string $tenantId = null,
    ): ExecutionSnapshot {
        $safeCorr = rawurlencode(self::requireNonBlank($correlationId, 'correlationId'));
        $safeEvent = self::requireNonBlank($event, 'event');
        $headers = [
            'Idempotency-Key' => self::nonBlankOrDefault($idempotencyKey, self::uuidV4()),
            'X-Tenant-Id' => self::nonBlankOrDefault($tenantId, $this->tenantId),
        ];
        if ($traceId !== null && trim($traceId) !== '') {
            $headers['X-Trace-Id'] = $traceId;
        }
        if ($traceparent !== null && trim($traceparent) !== '') {
            $headers['traceparent'] = $traceparent;
        }

        $decoded = $this->requestJson(
            'POST',
            "/v1/workflows/resume/{$safeCorr}",
            ['event' => $safeEvent, 'data' => (object) $data],
            $headers
        );
        return ExecutionSnapshot::fromArray($decoded);
    }

    public function getExecution(
        string $executionId,
        ?string $tenantId = null,
        ?string $traceId = null,
        ?string $traceparent = null,
    ): ExecutionDetails {
        $safeId = rawurlencode(self::requireNonBlank($executionId, 'executionId'));
        $headers = ['X-Tenant-Id' => self::nonBlankOrDefault($tenantId, $this->tenantId)];
        if ($traceId !== null && trim($traceId) !== '') {
            $headers['X-Trace-Id'] = $traceId;
        }
        if ($traceparent !== null && trim($traceparent) !== '') {
            $headers['traceparent'] = $traceparent;
        }
        $data = $this->requestJson('GET', "/v1/executions/{$safeId}", null, $headers);
        return ExecutionDetails::fromArray($data);
    }

    public function waitForCompletion(string $executionId, float $timeoutSeconds = 30.0, ?string $tenantId = null): ExecutionDetails
    {
        $deadline = microtime(true) + $timeoutSeconds;
        $intervalUs = 100_000;
        while (true) {
            $details = $this->getExecution($executionId, $tenantId);
            if ($details->execution->status->isTerminal()) {
                return $details;
            }
            $remainingUs = (int) (($deadline - microtime(true)) * 1_000_000);
            if ($remainingUs <= 0) {
                throw new NetivotException(408, 'POLL_TIMEOUT', "Execution '{$executionId}' did not complete within {$timeoutSeconds}s");
            }
            $jitterUs = random_int(0, max(1, intdiv($intervalUs, 2)));
            usleep(min($remainingUs, $intervalUs + $jitterUs));
            $intervalUs = min(1_000_000, $intervalUs * 2);
        }
    }

    /**
     * @return list<WorkflowSummary>
     */
    public function listWorkflows(): array
    {
        $items = $this->requestJson('GET', '/v1/workflows');
        $out = [];
        foreach ($items as $row) {
            if (is_array($row)) {
                $out[] = WorkflowSummary::fromArray($row);
            }
        }
        return $out;
    }

    public function forceCompensate(string $executionId, string $reason = 'Manual compensation'): ExecutionSnapshot
    {
        $safeId = rawurlencode(self::requireNonBlank($executionId, 'executionId'));
        $data = $this->requestJson(
            'POST',
            "/v1/admin/executions/{$safeId}/compensate",
            ['reason' => $reason],
            ['Idempotency-Key' => self::uuidV4()]
        );
        return ExecutionSnapshot::fromArray($data);
    }

    public function retryExecution(string $executionId): ExecutionSnapshot
    {
        $safeId = rawurlencode(self::requireNonBlank($executionId, 'executionId'));
        $data = $this->requestJson(
            'POST',
            "/v1/admin/executions/{$safeId}/retry",
            null,
            ['Idempotency-Key' => self::uuidV4()]
        );
        return ExecutionSnapshot::fromArray($data);
    }

    /**
     * @return list<Tenant>
     */
    public function listTenants(): array
    {
        $items = $this->requestJson('GET', '/v1/admin/tenants');
        $out = [];
        foreach ($items as $row) {
            if (is_array($row)) {
                $out[] = Tenant::fromArray($row);
            }
        }
        return $out;
    }

    /**
     * @param array<string, mixed> $metadata
     */
    public function createTenant(string $id, string $name, array $metadata = []): Tenant
    {
        self::requireNonBlank($id, 'id');
        self::requireNonBlank($name, 'name');
        $data = $this->requestJson(
            'POST',
            '/v1/admin/tenants',
            ['id' => $id, 'name' => $name, 'metadata' => (object) $metadata]
        );
        return Tenant::fromArray($data);
    }

    public function updateTenantStatus(string $tenantId, TenantStatus $status): Tenant
    {
        $safeTenant = rawurlencode(self::requireNonBlank($tenantId, 'tenantId'));
        $data = $this->requestJson(
            'PATCH',
            "/v1/admin/tenants/{$safeTenant}/status",
            ['status' => $status->value]
        );
        return Tenant::fromArray($data);
    }

    /**
     * @return array<string, mixed>
     */
    public function pollTask(string $queueName, string $workerId, int $leaseMs = 30000, ?string $tenantId = null): array
    {
        return $this->requestJson(
            'POST',
            '/v1/tasks/poll',
            ['queue_name' => $queueName, 'worker_id' => $workerId, 'lease_ms' => $leaseMs],
            ['X-Tenant-Id' => $this->resolveTenant($tenantId)]
        );
    }

    /**
     * @param array<string, mixed> $result
     */
    public function completeTask(string $taskId, string $taskToken, array $result = [], ?string $tenantId = null): ExecutionSnapshot
    {
        $data = $this->requestJson(
            'POST',
            '/v1/tasks/' . rawurlencode($taskId) . '/complete',
            ['task_token' => $taskToken, 'result' => (object) $result],
            ['X-Tenant-Id' => $this->resolveTenant($tenantId)]
        );
        return ExecutionSnapshot::fromArray($data);
    }

    /**
     * @param array<string, mixed> $payload
     * @return array<string, mixed>
     */
    public function sendSignal(string $correlationId, string $signalName, array $payload = [], ?string $tenantId = null): array
    {
        return $this->requestJson(
            'POST',
            '/v1/workflows/signals/' . rawurlencode($correlationId) . '/' . rawurlencode($signalName),
            $payload === [] ? (object) [] : $payload,
            ['X-Tenant-Id' => $this->resolveTenant($tenantId)]
        );
    }

    /**
     * @return list<array<string, mixed>>
     */
    public function listHumanTasks(?string $tenantId = null): array
    {
        return $this->requestJson(
            'GET',
            '/v1/human-tasks',
            null,
            ['X-Tenant-Id' => $this->resolveTenant($tenantId)]
        );
    }

    /**
     * @param array<string, mixed> $formData
     */
    public function completeHumanTask(string $taskId, bool $approved, array $formData = [], ?string $tenantId = null): ExecutionSnapshot
    {
        $data = $this->requestJson(
            'POST',
            '/v1/human-tasks/' . rawurlencode($taskId) . '/complete',
            ['approved' => $approved, 'form_data' => (object) $formData],
            ['X-Tenant-Id' => $this->resolveTenant($tenantId)]
        );
        return ExecutionSnapshot::fromArray($data);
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

        $maxAttempts = max(1, $this->maxAttempts);
        for ($attempt = 1; ; $attempt++) {
            try {
                $resp = $this->transport->send($method, $this->baseUrl . $path, $headers, $jsonBody);
                $statusCode = $resp['statusCode'];
                $rawBody = $resp['body'];

                if ($statusCode < 200 || $statusCode >= 300) {
                    $decoded = json_decode($rawBody, true);
                    $code = is_array($decoded) && isset($decoded['error']) ? (string) $decoded['error'] : "HTTP_{$statusCode}";
                    $msg = is_array($decoded) && isset($decoded['message']) ? (string) $decoded['message'] : $rawBody;
                    $err = new NetivotException($statusCode, $code, $msg);
                    if ($attempt >= $maxAttempts || !$err->isRetryable()) {
                        throw $err;
                    }
                } else {
                    if ($rawBody === '') {
                        throw new NetivotException($statusCode, 'EMPTY_RESPONSE', 'Expected JSON response body');
                    }
                    $decoded = json_decode($rawBody, true, 512, JSON_THROW_ON_ERROR);
                    if (!is_array($decoded)) {
                        throw new NetivotException($statusCode, 'INVALID_PAYLOAD', 'Expected JSON object/array');
                    }
                    return $decoded;
                }
            } catch (NetivotException $err) {
                $isNetwork = $err->statusCode === 0;
                if ($attempt >= $maxAttempts || (!$isNetwork && !$err->isRetryable())) {
                    throw $err;
                }
            }

            $expMs = min($this->maxDelayMs, $this->baseDelayMs << min($attempt - 1, 10));
            if ($expMs > 0) {
                usleep(random_int(0, $expMs) * 1000);
            }
        }
    }

    private static function requireNonBlank(string $value, string $field): string
    {
        if (trim($value) === '') {
            throw new InvalidArgumentException("{$field} must not be blank");
        }
        return $value;
    }

    private static function nonBlankOrDefault(?string $value, string $fallback): string
    {
        return ($value !== null && trim($value) !== '') ? $value : $fallback;
    }

    private static function uuidV4(): string
    {
        $bytes = random_bytes(16);
        $bytes[6] = chr((ord($bytes[6]) & 0x0f) | 0x40);
        $bytes[8] = chr((ord($bytes[8]) & 0x3f) | 0x80);
        return vsprintf('%s%s-%s-%s-%s-%s%s%s', str_split(bin2hex($bytes), 4));
    }
}
