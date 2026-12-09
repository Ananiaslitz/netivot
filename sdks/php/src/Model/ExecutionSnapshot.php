<?php

declare(strict_types=1);

namespace KtorSec\Sdk\Model;

use KtorSec\Sdk\Enum\ExecutionStatus;
use KtorSec\Sdk\Exception\KtorSecException;

final readonly class ExecutionSnapshot
{
    /**
     * @param array<string, mixed> $contextData
     */
    public function __construct(
        public string $executionId,
        public string $workflowName,
        public string $workflowVersion,
        public string $idempotencyKey,
        public string $correlationId,
        public string $currentState,
        public ExecutionStatus $status,
        public array $contextData,
        public ?string $timeoutAt,
        public ?string $traceId,
        public string $tenantId,
        public int $version,
        public string $createdAt,
        public string $updatedAt,
    ) {
    }

    /**
     * @param array<string, mixed> $data
     */
    public static function fromArray(array $data): self
    {
        $rawStatus = (string) ($data['status'] ?? '');
        $status = ExecutionStatus::tryFrom($rawStatus)
            ?? throw new KtorSecException(500, 'INVALID_PAYLOAD', "Unknown execution status '{$rawStatus}'");

        return new self(
            executionId: (string) ($data['execution_id'] ?? ''),
            workflowName: (string) ($data['workflow_name'] ?? ''),
            workflowVersion: (string) ($data['workflow_version'] ?? ''),
            idempotencyKey: (string) ($data['idempotency_key'] ?? ''),
            correlationId: (string) ($data['correlation_id'] ?? ''),
            currentState: (string) ($data['current_state'] ?? ''),
            status: $status,
            contextData: is_array($data['context_data'] ?? null) ? $data['context_data'] : [],
            timeoutAt: isset($data['timeout_at']) ? (string) $data['timeout_at'] : null,
            traceId: isset($data['trace_id']) ? (string) $data['trace_id'] : null,
            tenantId: (string) ($data['tenant_id'] ?? 'default'),
            version: (int) ($data['version'] ?? 1),
            createdAt: (string) ($data['created_at'] ?? ''),
            updatedAt: (string) ($data['updated_at'] ?? ''),
        );
    }
}
