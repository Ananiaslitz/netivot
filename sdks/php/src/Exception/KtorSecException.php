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
}
