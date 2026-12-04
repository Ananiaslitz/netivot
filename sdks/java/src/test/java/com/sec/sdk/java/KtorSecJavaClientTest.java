package com.sec.sdk.java;

import com.sun.net.httpserver.HttpServer;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;

public class KtorSecJavaClientTest {
    public static void main(String[] args) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/workflows/pix-cashout/executions", exchange -> {
            String tenant = exchange.getRequestHeaders().getFirst("X-Tenant-Id");
            String auth = exchange.getRequestHeaders().getFirst("Authorization");
            if (!"bank-a".equals(tenant) || !"Bearer jwt-java".equals(auth)) {
                exchange.sendResponseHeaders(400, -1);
                return;
            }
            byte[] resp = "{\"status\":\"WAITING_ASYNC\"}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(202, resp.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(resp);
            }
        });
        server.createContext("/v1/admin/tenants", exchange -> {
            byte[] resp = "{\"error\":\"TENANT_ALREADY_EXISTS\"}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(409, resp.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(resp);
            }
        });
        server.start();

        try {
            String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
            KtorSecJavaClient client = new KtorSecJavaClient(baseUrl, "bank-a", "jwt-java");

            String started = client.startExecution("pix-cashout", "{\"amount\":100}");
            if (!started.contains("WAITING_ASYNC")) {
                throw new AssertionError("Expected WAITING_ASYNC, got " + started);
            }

            boolean threw409 = false;
            try {
                client.createTenant("bank-a", "Bank A");
            } catch (KtorSecException ex) {
                threw409 = ex.getStatusCode() == 409;
            }
            if (!threw409) {
                throw new AssertionError("Expected KtorSecException 409");
            }
            System.out.println("Java 21 SDK tests PASSED");
        } finally {
            server.stop(0);
        }
    }
}
