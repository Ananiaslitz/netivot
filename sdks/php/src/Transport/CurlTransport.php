<?php

declare(strict_types=1);

namespace Netivot\Sdk\Transport;

use CurlHandle;
use Netivot\Sdk\Exception\NetivotException;

final class CurlTransport implements HttpTransportInterface
{
    private ?CurlHandle $handle = null;

    public function __construct(
        private readonly float $timeoutSeconds = 15.0,
        private readonly float $connectTimeoutSeconds = 5.0,
    ) {
    }

    public function __destruct()
    {
        if ($this->handle !== null) {
            curl_close($this->handle);
            $this->handle = null;
        }
    }

    public function send(string $method, string $url, array $headers, ?string $body = null): array
    {
        if ($this->handle === null) {
            $ch = curl_init();
            if ($ch === false) {
                throw new NetivotException(0, 'CURL_INIT_FAILED', 'Failed to initialize cURL');
            }
            $this->handle = $ch;
        } else {
            curl_reset($this->handle);
        }

        $headerLines = [];
        foreach ($headers as $k => $v) {
            $headerLines[] = "{$k}: {$v}";
        }

        curl_setopt_array($this->handle, [
            CURLOPT_URL => $url,
            CURLOPT_CUSTOMREQUEST => $method,
            CURLOPT_RETURNTRANSFER => true,
            CURLOPT_CONNECTTIMEOUT_MS => max(1, (int) round($this->connectTimeoutSeconds * 1000)),
            CURLOPT_TIMEOUT_MS => max(1, (int) round($this->timeoutSeconds * 1000)),
            CURLOPT_HTTPHEADER => $headerLines,
        ]);

        if ($body !== null) {
            curl_setopt($this->handle, CURLOPT_POSTFIELDS, $body);
        }

        $rawBody = curl_exec($this->handle);
        if ($rawBody === false) {
            $err = curl_error($this->handle);
            throw new NetivotException(0, 'NETWORK_ERROR', $err);
        }

        $statusCode = (int) curl_getinfo($this->handle, CURLINFO_HTTP_CODE);

        return [
            'statusCode' => $statusCode,
            'body' => (string) $rawBody,
        ];
    }
}
