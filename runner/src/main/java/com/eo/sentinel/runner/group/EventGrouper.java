package com.eo.sentinel.runner.group;

import com.eo.sentinel.runner.parse.LogEvent;
import com.eo.sentinel.runner.parse.Normaliser;
import com.eo.sentinel.runner.parse.StackAnalyzer;
import com.eo.sentinel.runner.parse.StackAnalyzer.StackInfo;
import com.eo.sentinel.runner.sanitise.Redactor;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Turns parsed events into incident groups. Only ERROR and WARN records open groups; the INFO
 * "Execution Start/End/Failed" lines from the logging aspect are used to rebuild the controller to
 * service call path behind each error, joined by trace id.
 */
public class EventGrouper {

    private static final Pattern EXECUTION = Pattern.compile("^(\\w+)\\.(\\w+) : Execution (Start|End|Failed)$");
    private static final int MAX_EXCERPT_CHARS = 4096;
    private static final int MAX_LINE_CHARS = 500;
    private static final int MAX_FRAMES = 30;
    private static final int MAX_OCCURRENCES = 5;
    private static final int MAX_CALL_PATH = 10;

    private record Call(Instant at, String label, String phase) {
    }

    private final StackAnalyzer analyzer;
    private final Redactor redactor;

    public EventGrouper(StackAnalyzer analyzer, Redactor redactor) {
        this.analyzer = analyzer;
        this.redactor = redactor;
    }

    /** Groups ordered by level (errors first) then by how often they occurred. Evidence ids run L1, L2... */
    public List<IncidentGroup> group(List<LogEvent> events) {
        Map<String, List<Call>> calls = callIndex(events);
        Map<String, IncidentGroup> groups = new LinkedHashMap<>();
        Map<String, List<LogEvent>> members = new HashMap<>();
        Map<String, List<List<String>>> stacks = new HashMap<>();
        for (LogEvent e : events) {
            String level = e.level().toUpperCase();
            if (!(level.equals("ERROR") || level.equals("WARN") || level.equals("FATAL"))) {
                continue;
            }
            StackInfo info = analyzer.analyze(e);
            String logMessage = redactor.redact(e.message());
            String exceptionType = info.rootExceptionType();
            String rootMessage = info.rootMessage() == null ? "" : redactor.redact(info.rootMessage());
            String basis = info.hasException() && !rootMessage.isBlank() ? rootMessage : logMessage;
            String normalised = Normaliser.normalise(basis);
            List<String> callPath = callPath(e, calls);
            IncidentGroup g = groups.computeIfAbsent(
                    key(level, exceptionType, e.logger(), normalised, info.firstAppFrame()),
                    k -> new IncidentGroup(level, exceptionType, e.logger(), normalised, info.firstAppFrame()));
            g.add(e.at(), truncate(basis, 1000), endpoint(callPath));
            members.computeIfAbsent(g.key(), k -> new ArrayList<>()).add(e);
            stacks.computeIfAbsent(g.key(), k -> new ArrayList<>()).add(callPath);
        }
        List<IncidentGroup> ordered = new ArrayList<>(groups.values());
        ordered.sort(Comparator.<IncidentGroup, Integer>comparing(g -> rank(g.level()))
                .thenComparing(Comparator.comparingInt(IncidentGroup::count).reversed()));
        int evidence = 1;
        for (IncidentGroup g : ordered) {
            List<LogEvent> evs = members.get(g.key());
            List<List<String>> paths = stacks.get(g.key());
            for (int idx : representativeIndexes(evs.size())) {
                LogEvent e = evs.get(idx);
                StackInfo info = analyzer.analyze(e);
                List<String> frames = analyzer.summarise(info.frames(), MAX_FRAMES);
                g.occurrences().add(new IncidentGroup.Occurrence(e.at(), e.traceId().isBlank() ? null : e.traceId(),
                        excerpt(e, frames), frames, paths.get(idx), "L" + evidence++));
            }
        }
        return ordered;
    }

    private static String key(String level, String exceptionType, String logger, String normalised, String frame) {
        return String.join("|", level, exceptionType == null ? "" : exceptionType,
                exceptionType == null ? logger : "", normalised, frame == null ? "" : frame);
    }

    private static int rank(String level) {
        return switch (level) {
            case "FATAL" -> 0;
            case "ERROR" -> 1;
            default -> 2;
        };
    }

    private Map<String, List<Call>> callIndex(List<LogEvent> events) {
        Map<String, List<Call>> index = new HashMap<>();
        for (LogEvent e : events) {
            if (e.traceId().isBlank() || !e.level().equalsIgnoreCase("INFO")) {
                continue;
            }
            Matcher m = EXECUTION.matcher(e.message().trim());
            if (m.matches()) {
                index.computeIfAbsent(e.traceId(), k -> new ArrayList<>())
                        .add(new Call(e.at(), m.group(1) + "." + m.group(2), m.group(3)));
            }
        }
        return index;
    }

    private List<String> callPath(LogEvent e, Map<String, List<Call>> calls) {
        List<Call> all = calls.get(e.traceId());
        if (all == null) {
            return List.of();
        }
        Set<String> failed = new TreeSet<>();
        Set<String> path = new LinkedHashSet<>();
        for (Call c : all) {
            if (c.at().isAfter(e.at())) {
                break;
            }
            if (c.phase().equals("Failed")) {
                failed.add(c.label());
            } else if (c.phase().equals("Start")) {
                path.add(c.label());
            }
        }
        List<String> out = new ArrayList<>();
        for (String label : path) {
            out.add(failed.contains(label) ? label + " [failed]" : label);
        }
        return out.size() > MAX_CALL_PATH ? out.subList(out.size() - MAX_CALL_PATH, out.size()) : out;
    }

    private static String endpoint(List<String> callPath) {
        return callPath.stream().filter(c -> c.split("\\.")[0].endsWith("Controller")).findFirst()
                .map(c -> c.replace(" [failed]", "")).orElse(null);
    }

    /** First, last and a spread in between, at most five. */
    static List<Integer> representativeIndexes(int n) {
        Set<Integer> picks = new LinkedHashSet<>();
        picks.add(0);
        if (n > 1) {
            picks.add(n - 1);
        }
        for (int q = 1; q <= 3 && picks.size() < MAX_OCCURRENCES; q++) {
            picks.add(Math.min(n - 1, n * q / 4));
        }
        return new ArrayList<>(picks);
    }

    private String excerpt(LogEvent e, List<String> keptFrames) {
        Set<String> keep = new LinkedHashSet<>(keptFrames);
        StringBuilder sb = new StringBuilder();
        append(sb, e.at() + " " + e.level() + " " + e.logger() + " - " + e.message());
        for (String line : e.continuation()) {
            String t = line.trim();
            if (t.startsWith("at ") && !keep.contains(t.substring(3))) {
                continue;
            }
            append(sb, line);
            if (sb.length() >= MAX_EXCERPT_CHARS) {
                break;
            }
        }
        String redacted = redactor.redact(sb.toString());
        return truncate(redacted, MAX_EXCERPT_CHARS);
    }

    private static void append(StringBuilder sb, String line) {
        if (sb.length() > 0) {
            sb.append('\n');
        }
        sb.append(truncate(line, MAX_LINE_CHARS));
    }

    private static String truncate(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max);
    }
}
