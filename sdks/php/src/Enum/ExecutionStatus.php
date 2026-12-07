<?php

declare(strict_types=1);

namespace KtorSec\Sdk\Enum;

enum ExecutionStatus: string
{
    case RUNNING = 'RUNNING';
    case WAITING_ASYNC = 'WAITING_ASYNC';
    case COMPLETED = 'COMPLETED';
    case FAILED = 'FAILED';
    case COMPENSATING = 'COMPENSATING';
    case COMPENSATED = 'COMPENSATED';
    case COMPENSATION_FAILED = 'COMPENSATION_FAILED';

    public function isTerminal(): bool
    {
        return match ($this) {
            self::COMPLETED, self::FAILED, self::COMPENSATED, self::COMPENSATION_FAILED => true,
            self::RUNNING, self::WAITING_ASYNC, self::COMPENSATING => false,
        };
    }
}
