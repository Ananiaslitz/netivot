<?php

declare(strict_types=1);

namespace KtorSec\Sdk\Transport;

interface HttpTransportInterface
{
    /**
     * @param array<string, string> $headers
     * @return array{statusCode: int, body: string}
     */
    public function send(string $method, string $url, array $headers, ?string $body = null): array;
}
