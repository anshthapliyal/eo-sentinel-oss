package com.eo.sentinel.runner.client;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Reads log lines from Loki through the Grafana data-source proxy, oldest first, in pages.
 * Entries that share a timestamp across a page boundary are de-duplicated, so none are lost.
 */
public class LokiClient {

    /** One log line with its stream identity (labels joined into a stable key) and nanosecond timestamp. */
    public record LogLine(String stream, long tsNanos, String text) {
        public Instant instant() {
            return Instant.ofEpochSecond(0, tsNanos);
        }
    }

    /** Result of a read, with the reason it stopped early when a limit was hit. */
    public record ReadResult(List<LogLine> lines, boolean truncated, String truncatedReason) {
    }

    public static class LokiException extends RuntimeException {
        public LokiException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    private final HttpClient http;
    private final String queryRangeUrl;
    private final String token;
    private final Duration timeout;
    private final JsonMapper mapper;
    private final int pageSize;
    private final int maxLines;
    private final long maxBytes;
    private final long chunkNanos;

    public LokiClient(String grafanaBaseUrl, String datasourceUid, String token, Duration timeout, JsonMapper mapper,
            int pageSize, int maxLines, long maxBytes, int chunkHours) {
        this.http = HttpClient.newBuilder().connectTimeout(timeout).build();
        this.queryRangeUrl = grafanaBaseUrl.replaceAll("/+$", "") + "/api/datasources/proxy/uid/" + datasourceUid
                + "/loki/api/v1/query_range";
        this.token = token;
        this.timeout = timeout;
        this.mapper = mapper;
        this.pageSize = pageSize;
        this.maxLines = maxLines;
        this.maxBytes = maxBytes;
        this.chunkNanos = Duration.ofHours(chunkHours).toNanos();
    }

    /** Confirms Grafana is reachable and the token may read the Loki data source; returns its name. */
    public String ping() {
        String url = queryRangeUrl.substring(0, queryRangeUrl.indexOf("/loki/api/v1/query_range"))
                .replace("/api/datasources/proxy/uid/", "/api/datasources/uid/");
        HttpRequest req = HttpRequest.newBuilder(URI.create(url)).timeout(timeout)
                .header("Authorization", "Bearer " + token).header("Accept", "application/json").GET().build();
        try {
            HttpResponse<String> r = http.send(req, HttpResponse.BodyHandlers.ofString());
            if (r.statusCode() == 401 || r.statusCode() == 403) {
                throw new LokiException("Grafana rejected the token (HTTP " + r.statusCode() + ")", null);
            }
            if (r.statusCode() != 200) {
                throw new LokiException("Grafana answered HTTP " + r.statusCode(), null);
            }
            JsonNode ds = mapper.readTree(r.body());
            return ds.path("name").asString("?") + " (" + ds.path("type").asString("?") + ")";
        } catch (IOException e) {
            throw new LokiException("Cannot reach Grafana (is the VPN up?): " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new LokiException("Interrupted", e);
        }
    }

    /** Reads every line of the selector in [start, end), within the configured limits. */
    public ReadResult read(String selector, Instant start, Instant end) {
        List<LogLine> all = new ArrayList<>();
        long bytes = 0;
        long from = toNanos(start);
        long to = toNanos(end);
        for (long chunkStart = from; chunkStart < to; chunkStart += chunkNanos) {
            long chunkEnd = Math.min(chunkStart + chunkNanos, to);
            long cursor = chunkStart;
            Set<String> seenAtCursor = new HashSet<>();
            while (true) {
                List<LogLine> page = page(selector, cursor, chunkEnd);
                List<LogLine> fresh = new ArrayList<>();
                for (LogLine l : page) {
                    if (l.tsNanos() == cursor && !seenAtCursor.add(l.stream() + "\u0000" + l.text())) {
                        continue;
                    }
                    fresh.add(l);
                }
                for (LogLine l : fresh) {
                    all.add(l);
                    bytes += l.text().length();
                    if (all.size() >= maxLines) {
                        return new ReadResult(sorted(all), true, "max-lines " + maxLines);
                    }
                    if (bytes >= maxBytes) {
                        return new ReadResult(sorted(all), true, "max-bytes " + maxBytes);
                    }
                }
                if (page.size() < pageSize || fresh.isEmpty() && page.isEmpty()) {
                    break;
                }
                long last = page.stream().mapToLong(LogLine::tsNanos).max().orElse(cursor);
                if (last == cursor && fresh.isEmpty()) {
                    cursor = last + 1;
                    seenAtCursor.clear();
                } else {
                    if (last != cursor) {
                        seenAtCursor.clear();
                    }
                    cursor = last;
                    for (LogLine l : page) {
                        if (l.tsNanos() == last) {
                            seenAtCursor.add(l.stream() + "\u0000" + l.text());
                        }
                    }
                }
            }
        }
        return new ReadResult(sorted(all), false, null);
    }

    private static List<LogLine> sorted(List<LogLine> lines) {
        lines.sort(Comparator.comparingLong(LogLine::tsNanos));
        return lines;
    }

    private List<LogLine> page(String selector, long startNanos, long endNanos) {
        String url = queryRangeUrl + "?query=" + enc(selector) + "&start=" + startNanos + "&end=" + endNanos
                + "&limit=" + pageSize + "&direction=forward";
        HttpRequest req = HttpRequest.newBuilder(URI.create(url)).timeout(timeout)
                .header("Authorization", "Bearer " + token).header("Accept", "application/json").GET().build();
        try {
            HttpResponse<String> r = http.send(req, HttpResponse.BodyHandlers.ofString());
            if (r.statusCode() == 401 || r.statusCode() == 403) {
                throw new LokiException("Grafana rejected the token (HTTP " + r.statusCode() + ")", null);
            }
            if (r.statusCode() != 200) {
                throw new LokiException("Grafana answered HTTP " + r.statusCode() + ": " + abbreviate(r.body()), null);
            }
            return parse(mapper.readTree(r.body()));
        } catch (IOException e) {
            throw new LokiException("Cannot reach Grafana (is the VPN up?): " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new LokiException("Interrupted while reading logs", e);
        }
    }

    List<LogLine> parse(JsonNode root) {
        List<LogLine> out = new ArrayList<>();
        JsonNode results = root.path("data").path("result");
        for (JsonNode series : results) {
            String stream = streamKey(series.path("stream"));
            for (JsonNode v : series.path("values")) {
                out.add(new LogLine(stream, Long.parseLong(v.get(0).asString()), v.get(1).asString()));
            }
        }
        out.sort(Comparator.comparingLong(LogLine::tsNanos));
        return out;
    }

    private static String streamKey(JsonNode labels) {
        List<String> parts = new ArrayList<>();
        labels.propertyNames().forEach(n -> parts.add(n + "=" + labels.get(n).asString()));
        parts.sort(String::compareTo);
        return String.join(",", parts);
    }

    private static long toNanos(Instant i) {
        return i.getEpochSecond() * 1_000_000_000L + i.getNano();
    }

    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }

    private static String abbreviate(String s) {
        return s == null ? "" : s.length() > 300 ? s.substring(0, 300) + "..." : s;
    }
}
