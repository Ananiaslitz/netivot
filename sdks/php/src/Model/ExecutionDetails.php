<?php

declare(strict_types=1);

namespace KtorSec\Sdk\Model;

final readonly class ExecutionDetails
{
    /**
     * @param list<ExecutionEvent> $events
     */
    public function __construct(
        public ExecutionSnapshot $execution,
        public array $events,
    ) {
    }

    /**
     * @param array<string, mixed> $data
     */
    public static function fromArray(array $data): self
    {
        $eventsRaw = is_array($data['events'] ?? null) ? $data['events'] : [];
        $events = array_values(array_map(
            static fn (array $item): ExecutionEvent => ExecutionEvent::fromArray($item),
            array_filter($eventsRaw, 'is_array')
        ));

        return new self(
            execution: ExecutionSnapshot::fromArray(
                is_array($data['execution'] ?? null) ? $data['execution'] : []
            ),
            events: $events,
        );
    }
}
