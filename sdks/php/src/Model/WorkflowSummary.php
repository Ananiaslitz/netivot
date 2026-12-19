<?php

declare(strict_types=1);

namespace Netivot\Sdk\Model;

final readonly class WorkflowSummary
{
    /**
     * @param list<array<string, mixed>> $states
     */
    public function __construct(
        public string $name,
        public string $version,
        public string $initialState,
        public string $checksumSha256,
        public array $states,
    ) {
    }

    /**
     * @param array<string, mixed> $data
     */
    public static function fromArray(array $data): self
    {
        $statesRaw = is_array($data['states'] ?? null) ? $data['states'] : [];
        return new self(
            name: (string) ($data['name'] ?? ''),
            version: (string) ($data['version'] ?? ''),
            initialState: (string) ($data['initial_state'] ?? ''),
            checksumSha256: (string) ($data['checksum_sha256'] ?? ''),
            states: array_values(array_filter($statesRaw, 'is_array')),
        );
    }
}
