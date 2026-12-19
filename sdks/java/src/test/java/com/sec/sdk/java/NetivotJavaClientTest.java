package com.sec.sdk.java;

import com.sec.sdk.java.NetivotModels.ExecutionSnapshot;
import com.sec.sdk.java.NetivotModels.RetryPolicy;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class NetivotJavaClientTest {

    @Test
    void startResumeAndRetryReuseIdempotencyKeyAndParseErrors() throws Exception {
        List<String> seenIdemKeys = new ArrayList<>();
        AtomicInteger attempts = new AtomicInteger(0);

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/workflows/", exchange -> {
            assertEquals("/v1/workflows/pix%20cashout/executions", exchange.getRequestURI().getRawPath());
            assertEquals("bank-a", exchange.getRequestHeaders().getFirst("X-Tenant-Id"));
            assertEquals("Bearer jwt-java", exchange.getRequestHeaders().getFirst("Authorization"));
            seenIdemKeys.add(exchange.getRequestHeaders().getFirst("Idempotency-Key"));

            if (attempts.incrementAndGet() == 1) {
                byte[] err = "{\"error\":\"UNAVAILABLE\",\"message\":\"busy\"}".getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(503, err.length);
                try (OutputStream os = exchange.getResponseBody()) { os.write(err); }
                return;
            }
            byte[] ok = """
                {"execution_id":"01a285e8-9c4b-7000-b064-1b086ae55afd","workflow_name":"pix cashout",
                 "workflow_version":"1.0.0","idempotency_key":"k1","correlation_id":"c1",
                 "current_state":"DISPATCH_SPI","status":"WAITING_ASYNC","context_data":{},
                 "tenant_id":"bank-a","version":1,"created_at":"2026-12-17T00:00:00Z","updated_at":"2026-12-17T00:00:00Z"}
                """.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(202, ok.length);
            try (OutputStream os = exchange.getResponseBody()) { os.write(ok); }
        });
        server.createContext("/v1/admin/tenants", exchange -> {
            byte[] err = "{\"error\":\"TENANT_ALREADY_EXISTS\",\"message\":\"Exists\"}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(409, err.length);
            try (OutputStream os = exchange.getResponseBody()) { os.write(err); }
        });
        server.start();

        try (NetivotJavaClient client = new NetivotJavaClient(
            "http://127.0.0.1:" + server.getAddress().getPort(),
            "bank-a",
            "jwt-java",
            Duration.ofSeconds(5),
            null,
            new RetryPolicy(3, 1, 5)
        )) {
            ExecutionSnapshot snap = client.startExecution("pix cashout", Map.of("amount", 100));
            assertEquals(ExecutionStatus.WAITING_ASYNC, snap.status());
            assertEquals(2, seenIdemKeys.size());
            assertEquals(seenIdemKeys.get(0), seenIdemKeys.get(1));

            NetivotException ex = assertThrows(NetivotException.class,
                () -> client.createTenant("bank-a", "Bank A", Map.of()));
            assertEquals(409, ex.getStatusCode());
            assertEquals("TENANT_ALREADY_EXISTS", ex.getErrorCode());
            assertTrue(ex.isConflict());
        } finally {
            server.stop(0);
        }
    }
}
