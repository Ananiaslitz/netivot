# ktor-sec Multi-Language SDKs

Official client SDKs for **ktor-sec** across **Kotlin**, **Java 21**, **Go**, **TypeScript / Node.js**, and **PHP**.

All SDKs share consistent guarantees:
- Automatic `Idempotency-Key` & `X-Correlation-Id` UUIDv4 generation when omitted
- `X-Tenant-Id`, `X-Trace-Id`, and `Authorization: Bearer <jwt>` injection
- Typed API errors (`statusCode`, `errorCode`, `message`)
- Full coverage of Workflow execution (`start`, `resume`, `get`, `list`), Admin operations (`compensate`, `retry`), and Tenant Registry (`create`, `list`, `updateStatus`)

| Language | Location | Runtime / Dependencies | Test Command (Docker) |
|---|---|---|---|
| **Kotlin** | [ktor-sec-sdk](../ktor-sec-sdk) | JVM 21 / Ktor CIO | `gradle :ktor-sec-sdk:test` |
| **Java 21** | [sdks/java](java) | JDK 21 `java.net.http.HttpClient` + `jackson-databind` | `gradle test` |
| **Go** | [sdks/go](go) | Go 1.23+ stdlib `net/http` (zero deps) | `go test -v ./...` |
| **TypeScript / Node.js** | [sdks/typescript](typescript) | Node 20+ native `fetch` (zero runtime deps) | `npm ci && npm test` |
| **PHP** | [sdks/php](php) | PHP 8.2+ `ext-curl` + `ext-json` (zero deps) | `php -d zend.assertions=1 -d assert.exception=1 tests/KtorSecClientTest.php` |
