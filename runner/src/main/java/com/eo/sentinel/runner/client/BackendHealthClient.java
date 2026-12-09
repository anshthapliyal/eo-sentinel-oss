package com.eo.sentinel.runner.client;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

/** Checks that the hosted EO Sentinel backend is reachable. Uses the JDK client, no extra dependencies. */
public class BackendHealthClient {

    public record HealthResult(boolean up, String detail) {
    }

    private final HttpClient http;
    private final URI healthUri;
    private final Duration timeout;

    public BackendHealthClient(String baseUrl, Duration timeout) {
        this.http = HttpClient.newBuilder().connectTimeout(timeout).build();
        this.healthUri = URI.create(baseUrl.replaceAll("/+$", "") + "/actuator/health");
        this.timeout = timeout;
    }

    public HealthResult check() {
        HttpRequest request = HttpRequest.newBuilder(healthUri).timeout(timeout).GET().build();
        try {
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            boolean up = response.statusCode() == 200 && response.body().contains("\"UP\"");
            return new HealthResult(up, "HTTP " + response.statusCode());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new HealthResult(false, "interrupted");
        } catch (IOException e) {
            return new HealthResult(false, e.getClass().getSimpleName() + ": " + e.getMessage());
        }
    }
}
