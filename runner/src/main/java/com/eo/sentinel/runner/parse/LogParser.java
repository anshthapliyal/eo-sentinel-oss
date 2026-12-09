package com.eo.sentinel.runner.parse;

import com.eo.sentinel.runner.client.LokiClient.LogLine;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Rebuilds logical records from Loki lines. Loki delivers a stack trace as one entry per line, so a line
 * that is not a log header is attached to the previous header in the same stream. Lines that arrive
 * before any header (the window starts mid-trace) are counted as stitching failures, never dropped silently.
 *
 * <p>Header format (the monitored application's Logback pattern):
 * {@code %d{yyyy-MM-dd HH:mm:ss.SSS} [%thread] %-5level %logger{100} - [%X{traceId} userId=%X{userId}
 * sessionId=%X{sessionId:-no-session}] %msg}. User and session ids are discarded here and never leave it.
 */
public class LogParser {

    private static final Pattern HEADER = Pattern.compile(
            "^\\d{4}-\\d{2}-\\d{2}[ T]\\d{2}:\\d{2}:\\d{2}[.,]\\d{3}\\s+\\[([^\\]]*)\\]\\s+([A-Z]+)\\s+(\\S+)\\s+-\\s+"
                    + "\\[([^\\]]*)\\]\\s?(.*)$");

    public record ParseResult(List<LogEvent> events, int linesRead, int stitchingFailures) {
    }

    public ParseResult parse(List<LogLine> lines) {
        List<LogLine> ordered = new ArrayList<>(lines);
        ordered.sort(Comparator.comparingLong(LogLine::tsNanos));
        List<LogEvent> events = new ArrayList<>();
        Map<String, LogEvent> current = new HashMap<>();
        int stitchingFailures = 0;
        for (LogLine line : ordered) {
            String text = line.text();
            if (text == null || text.isBlank()) {
                continue;
            }
            Matcher m = HEADER.matcher(text);
            if (m.matches()) {
                LogEvent e = new LogEvent(line.instant(), line.stream(), m.group(1), m.group(2), m.group(3),
                        traceId(m.group(4)), m.group(5));
                events.add(e);
                current.put(line.stream(), e);
            } else {
                LogEvent owner = current.get(line.stream());
                if (owner == null) {
                    stitchingFailures++;
                } else {
                    owner.continuation().add(text);
                }
            }
        }
        return new ParseResult(events, ordered.size(), stitchingFailures);
    }

    /** The MDC bracket looks like "abc123 userId=42 sessionId=xyz"; only the trace id is kept. */
    static String traceId(String mdc) {
        for (String token : mdc.trim().split("\\s+")) {
            if (!token.isEmpty() && !token.startsWith("userId=") && !token.startsWith("sessionId=")) {
                return token;
            }
            return "";
        }
        return "";
    }
}
