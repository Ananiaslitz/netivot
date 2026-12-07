<?php

declare(strict_types=1);

namespace KtorSec\Sdk\Model;

use KtorSec\Sdk\Enum\TenantStatus;

final readonly class Tenant
{
    /**
     * @param array<string, mixed> $metadata
     */
    public function __construct(
        public string $id,
        public string $name,
        public TenantStatus $status,
        public array $metadata,
        public string $createdAt,
        public string $updatedAt,
    ) {
    }

    /**
     * @param array<string, mixed> $data
     */
    public static function fromArray(array $data): self
    {
        return new self(
            id: (string) ($data['id'] ?? ''),
            name: (string) ($data['name'] ?? ''),
            status: TenantStatus::from((string) ($data['status'] ?? 'ACTIVE')),
            metadata: is_array($data['metadata'] ?? null) ? $data['metadata'] : [],
            createdAt: (string) ($data['created_at'] ?? ''),
            updatedAt: (string) ($data['updated_at'] ?? ''),
        );
    }
}
