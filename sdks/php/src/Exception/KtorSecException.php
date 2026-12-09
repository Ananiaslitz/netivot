<?php

declare(strict_types=1);

namespace KtorSec\Sdk\Exception;

use RuntimeException;

final class KtorSecException extends RuntimeException
{
    public function __construct(
        public readonly int $statusCode,
        public readonly string $errorCode,
        string $message
    ) {
        parent::__construct("[{$statusCode}] {$errorCode}: {$message}", $statusCode);
    }

    public function isConflict(): bool
    {
        return $this->statusCode === 409;
    }

    public function isRetryable(): bool
    {
        return in_array($this->statusCode, [429, 502, 503, 504], true)
            || ($this->statusCode === 409 && $this->errorCode === 'OPTIMISTIC_LOCK_CONFLICT');
    }
}
