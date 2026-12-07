<?php

declare(strict_types=1);

namespace KtorSec\Sdk\Transport;

use KtorSec\Sdk\Exception\KtorSecException;

final class CurlTransport implements HttpTransportInterface
{
    public function __construct(
        private readonly int $timeoutSeconds = 15
    ) {
    }

    public function send(string $method, string $url, array $headers, ?string $body = null): array
    {
        $ch = curl_init($url);
        if ($ch === false) {
            throw new KtorSecException(0, 'CURL_INIT_FAILED', 'Failed to initialize cURL');
        }

        $headerLines = [];
        foreach ($headers as $k => $v) {
            $headerLines[] = "{$k}: {$v}";
        }

        curl_setopt_array($ch, [
            CURLOPT_CUSTOMREQUEST => $method,
            CURLOPT_RETURNTRANSFER => true,
            CURLOPT_TIMEOUT => $this->timeoutSeconds,
            CURLOPT_HTTPHEADER => $headerLines,
        ]);

        if ($body !== null) {
            curl_setopt($ch, CURLOPT_POSTFIELDS, $body);
        }

        $rawBody = curl_exec($ch);
        if ($rawBody === false) {
            $err = curl_error($ch);
            curl_close($ch);
            throw new KtorSecException(0, 'NETWORK_ERROR', $err);
        }

        $statusCode = (int) curl_getinfo($ch, CURLINFO_HTTP_CODE);
        curl_close($ch);

        return [
            'statusCode' => $statusCode,
            'body' => (string) $rawBody,
        ];
    }
}
