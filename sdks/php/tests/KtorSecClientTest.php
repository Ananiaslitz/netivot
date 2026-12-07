<?php

declare(strict_types=1);

spl_autoload_register(static function (string $class): void {
    $prefix = 'KtorSec\\Sdk\\';
    if (!str_starts_with($class, $prefix)) {
        return;
    }
    $relative = str_replace('\\', '/', substr($class, strlen($prefix)));
    $file = __DIR__ . '/../src/' . $relative . '.php';
    if (is_file($file)) {
        require $file;
    }
});

use KtorSec\Sdk\Enum\ExecutionStatus;
use KtorSec\Sdk\Enum\TenantStatus;
use KtorSec\Sdk\Exception\KtorSecException;
use KtorSec\Sdk\KtorSecClient;
use KtorSec\Sdk\Model\ExecutionDetails;
use KtorSec\Sdk\Model\ExecutionSnapshot;
use KtorSec\Sdk\Model\Tenant;
use KtorSec\Sdk\Transport\HttpTransportInterface;

$mockTransport = new class implements HttpTransportInterface {
    /** @var list<array{method: string, url: string, headers: array<string, string>, body: ?string}> */
    public array $requests = [];

    public function send(string $method, string $url, array $headers, ?string $body = null): array
    {
        $this->requests[] = compact('method', 'url', 'headers', 'body');

        if ($method === 'POST' && str_ends_with($url, '/executions')) {
            return [
                'statusCode' => 202,
                'body' => json_encode([
                    'execution_id' => '01a285e8-9c4b-7000-b064-1b086ae55afd',
                    'workflow_name' => 'pix-cashout',
                    'workflow_version' => '1.0.0',
                    'idempotency_key' => $headers['Idempotency-Key'],
                    'correlation_id' => $headers['X-Correlation-Id'],
                    'current_state' => 'DISPATCH_SPI',
                    'status' => 'WAITING_ASYNC',
                    'context_data' => ['amount' => 100.0],
                    'tenant_id' => 'bank-a',
                    'version' => 4,
                    'created_at' => '2026-12-17T12:00:00Z',
                    'updated_at' => '2026-12-17T12:00:00Z',
                ], JSON_THROW_ON_ERROR),
            ];
        }

        if ($method === 'GET' && str_contains($url, '/v1/executions/')) {
            return [
                'statusCode' => 200,
                'body' => json_encode([
                    'execution' => [
                        'execution_id' => '01a285e8-9c4b-7000-b064-1b086ae55afd',
                        'workflow_name' => 'pix-cashout',
                        'workflow_version' => '1.0.0',
                        'idempotency_key' => 'idem-1',
                        'correlation_id' => 'corr-php-1',
                        'current_state' => 'COMPLETED_END',
                        'status' => 'COMPLETED',
                        'context_data' => ['amount' => 100.0],
                        'tenant_id' => 'bank-a',
                        'version' => 6,
                        'created_at' => '2026-12-17T12:00:00Z',
                        'updated_at' => '2026-12-17T12:00:01Z',
                    ],
                    'events' => [
                        [
                            'id' => 'ev-1',
                            'sequence_num' => 1,
                            'state_name' => 'VALIDATE_ACCOUNT',
                            'event_type' => 'WORKFLOW_STARTED',
                            'payload' => ['amount' => 100.0],
                            'created_at' => '2026-12-17T12:00:00Z',
                        ],
                    ],
                ], JSON_THROW_ON_ERROR),
            ];
        }

        if ($method === 'PATCH' && str_ends_with($url, '/status')) {
            return [
                'statusCode' => 200,
                'body' => json_encode([
                    'id' => 'bank-b',
                    'name' => 'Bank B',
                    'status' => 'SUSPENDED',
                    'metadata' => [],
                    'created_at' => '2026-12-17T12:00:00Z',
                    'updated_at' => '2026-12-17T12:05:00Z',
                ], JSON_THROW_ON_ERROR),
            ];
        }

        if ($method === 'POST' && str_ends_with($url, '/v1/admin/tenants')) {
            return [
                'statusCode' => 403,
                'body' => json_encode(['error' => 'TENANT_SUSPENDED', 'message' => 'Suspended'], JSON_THROW_ON_ERROR),
            ];
        }

        return ['statusCode' => 404, 'body' => '{}'];
    }
};

$client = new KtorSecClient(
    baseUrl: 'http://ktor-sec.local:8080',
    tenantId: 'bank-a',
    bearerToken: 'jwt-php',
    transport: $mockTransport,
);

$snap = $client->startExecution('pix-cashout', ['amount' => 100.0], correlationId: 'corr-php-1');
assert($snap instanceof ExecutionSnapshot);
assert($snap->status === ExecutionStatus::WAITING_ASYNC);
assert($snap->status->isTerminal() === false);
assert($snap->tenantId === 'bank-a');
assert($mockTransport->requests[0]['headers']['X-Tenant-Id'] === 'bank-a');
assert($mockTransport->requests[0]['headers']['Authorization'] === 'Bearer jwt-php');

$details = $client->getExecution('01a285e8-9c4b-7000-b064-1b086ae55afd');
assert($details instanceof ExecutionDetails);
assert($details->execution->status === ExecutionStatus::COMPLETED);
assert($details->execution->status->isTerminal() === true);
assert(count($details->events) === 1);
assert($details->events[0]->sequenceNum === 1);

$tenant = $client->updateTenantStatus('bank-b', TenantStatus::SUSPENDED);
assert($tenant instanceof Tenant);
assert($tenant->status === TenantStatus::SUSPENDED);

$caught = false;
try {
    $client->createTenant('bank-b', 'Bank B');
} catch (KtorSecException $e) {
    $caught = $e->statusCode === 403 && $e->errorCode === 'TENANT_SUSPENDED';
}
assert($caught, 'Expected typed KtorSecException 403 TENANT_SUSPENDED');

echo "PHP 8.2+ Typed SDK tests PASSED\n";
