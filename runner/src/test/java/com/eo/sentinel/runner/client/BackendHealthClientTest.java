package com.eo.sentinel.runner.client;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class BackendHealthClientTest {

    private HttpServer server;

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop(0);
        }
    }

    private String startServer(int status, String body) throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/actuator/health", exchange -> {
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @Test
    void reportsUpWhenHealthIsUp() throws IOException {
        var client = new BackendHealthClient(startServer(200, "{\"status\":\"UP\"}"), Duration.ofSeconds(2));

        assertThat(client.check().up()).isTrue();
    }

    @Test
    void reportsDownWhenBackendReturnsServiceUnavailable() throws IOException {
        var client = new BackendHealthClient(startServer(503, "{\"status\":\"DOWN\"}"), Duration.ofSeconds(2));

        var result = client.check();

        assertThat(result.up()).isFalse();
        assertThat(result.detail()).contains("503");
    }

    @Test
    void reportsDownWhenNothingIsListening() throws IOException {
        String url = startServer(200, "{}");
        server.stop(0);
        var client = new BackendHealthClient(url, Duration.ofSeconds(2));

        assertThat(client.check().up()).isFalse();
    }
}
