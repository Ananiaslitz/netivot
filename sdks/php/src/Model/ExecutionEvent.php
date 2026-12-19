<?php

declare(strict_types=1);

namespace Netivot\Sdk\Model;

final readonly class ExecutionEvent
{
    /**
     * @param array<string, mixed> $payload
     */
    public function __construct(
        public string $id,
        public int $sequenceNum,
        public string $stateName,
        public string $eventType,
        public array $payload,
        public string $createdAt,
    ) {
    }

    /**
     * @param array<string, mixed> $data
     */
    public static function fromArray(array $data): self
    {
        return new self(
            id: (string) ($data['id'] ?? ''),
            sequenceNum: (int) ($data['sequence_num'] ?? 0),
            stateName: (string) ($data['state_name'] ?? ''),
            eventType: (string) ($data['event_type'] ?? ''),
            payload: is_array($data['payload'] ?? null) ? $data['payload'] : [],
            createdAt: (string) ($data['created_at'] ?? ''),
        );
    }
}
