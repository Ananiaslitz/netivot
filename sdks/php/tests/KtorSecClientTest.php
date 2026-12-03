<?php

declare(strict_types=1);

require __DIR__ . '/../src/KtorSecException.php';
require __DIR__ . '/../src/KtorSecClient.php';

use KtorSec\Sdk\KtorSecClient;
use KtorSec\Sdk\KtorSecException;

$requests = [];
$client = new KtorSecClient(
    baseUrl: 'http://ktor-sec.local:8080',
    tenantId: 'bank-a',
    bearerToken: 'jwt-php',
    transport: function (string $method, string $url, array $headers, ?string $body) use (&$requests): array {
        $requests[] = compact('method', 'url', 'headers', 'body');
        if ($method === 'POST' && str_ends_with($url, '/executions')) {
            return [202, json_encode([
                'execution_id' => '01a285e8-9c4b-7000-b064-1b086ae55afd',
                'status' => 'WAITING_ASYNC',
                'tenant_id' => 'bank-a',
            ])];
        }
        if ($method === 'POST' && str_ends_with($url, '/v1/admin/tenants')) {
            return [403, json_encode(['error' => 'TENANT_SUSPENDED', 'message' => 'Suspended'])];
        }
        return [404, '{}'];
    }
);

$snap = $client->startExecution('pix-cashout', ['amount' => 100.0], correlationId: 'corr-php-1');
assert($snap['status'] === 'WAITING_ASYNC', 'Expected WAITING_ASYNC');
assert($requests[0]['headers']['X-Tenant-Id'] === 'bank-a', 'Expected X-Tenant-Id=bank-a');
assert($requests[0]['headers']['Authorization'] === 'Bearer jwt-php', 'Expected Bearer token');
assert(!empty($requests[0]['headers']['Idempotency-Key']), 'Expected Idempotency-Key');

$caught = false;
try {
    $client->createTenant('bank-b', 'Bank B');
} catch (KtorSecException $e) {
    $caught = $e->statusCode === 403 && $e->errorCode === 'TENANT_SUSPENDED';
}
assert($caught, 'Expected typed KtorSecException 403 TENANT_SUSPENDED');

echo "PHP SDK tests PASSED\n";
