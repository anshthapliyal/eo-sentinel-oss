package com.eo.sentinel.runner.source;

import com.eo.sentinel.runner.group.IncidentGroup;
import com.eo.sentinel.runner.sanitise.Redactor;
import com.eo.sentinel.runner.source.SourceResolver.Resolved;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Picks the source files that matter for a set of incidents: the classes named in application stack
 * frames plus the controllers on the call path. Files come from the deployed commit via {@code git show},
 * are redacted like logs (code can contain keys), and are capped in number and size.
 */
public class SourceCollector {

    /** A file made available to the investigation as evidence S1, S2... */
    public record SourceFile(String id, String repo, String path, String sha, String content, boolean truncated) {
    }

    private static final Pattern FRAME_CLASS = Pattern.compile("^([\\w.$]+)\\.[\\w$<>]+\\(");

    private final String appPackage;
    private final int maxFiles;
    private final long maxTotalBytes;
    private final int maxFileBytes;
    private final Redactor redactor;

    public SourceCollector(String appPackage, int maxFiles, long maxTotalBytes, long maxFileBytes, Redactor redactor) {
        this.appPackage = appPackage;
        this.maxFiles = maxFiles;
        this.maxTotalBytes = maxTotalBytes;
        this.maxFileBytes = (int) maxFileBytes;
        this.redactor = redactor;
    }

    public List<SourceFile> collect(List<IncidentGroup> groups, Resolved resolved) {
        Set<String> classes = wantedClasses(groups);
        List<SourceFile> out = new ArrayList<>();
        long total = 0;
        for (var repoEntry : resolved.repos().entrySet()) {
            String repoName = repoEntry.getKey();
            GitRepo repo = repoEntry.getValue();
            String sha = resolved.shas().get(repoName);
            List<String> tree;
            try {
                tree = repo.listFiles(sha);
            } catch (IOException | IllegalStateException e) {
                continue;
            }
            Map<String, List<String>> bySimpleName = new HashMap<>();
            for (String path : tree) {
                if (path.endsWith(".java")) {
                    String name = path.substring(path.lastIndexOf('/') + 1);
                    bySimpleName.computeIfAbsent(name, k -> new ArrayList<>()).add(path);
                }
            }
            for (String cls : classes) {
                if (out.size() >= maxFiles || total >= maxTotalBytes) {
                    return out;
                }
                String path = locate(cls, bySimpleName);
                if (path == null || out.stream().anyMatch(f -> f.path().equals(path) && f.repo().equals(repoName))) {
                    continue;
                }
                try {
                    String raw = repo.show(sha, path, maxFileBytes + 1);
                    boolean truncated = raw.length() > maxFileBytes;
                    String content = redactor.redact(truncated ? raw.substring(0, maxFileBytes) : raw);
                    total += content.length();
                    out.add(new SourceFile("S" + (out.size() + 1), repoName, path, sha, content, truncated));
                } catch (IOException | IllegalStateException e) {
                    // File vanished at that commit or git failed: skip it, the rest of the evidence is still useful.
                }
            }
        }
        return out;
    }

    /** Fully qualified (or simple, for controllers on the call path) class names, most relevant first. */
    private Set<String> wantedClasses(List<IncidentGroup> groups) {
        Set<String> classes = new LinkedHashSet<>();
        for (IncidentGroup g : groups) {
            for (IncidentGroup.Occurrence o : g.occurrences()) {
                for (String frame : o.stack()) {
                    Matcher m = FRAME_CLASS.matcher(frame);
                    if (m.find() && m.group(1).startsWith(appPackage) && !m.group(1).contains("$$")) {
                        classes.add(outer(m.group(1)));
                    }
                }
                for (String call : o.callPath()) {
                    String simple = call.replace(" [failed]", "").split("\\.")[0];
                    if (!simple.isBlank()) {
                        classes.add(simple);
                    }
                }
            }
        }
        return classes;
    }

    private static String outer(String cls) {
        int dollar = cls.indexOf('$');
        return dollar > 0 ? cls.substring(0, dollar) : cls;
    }

    private static String locate(String cls, Map<String, List<String>> bySimpleName) {
        String simple = cls.substring(cls.lastIndexOf('.') + 1);
        List<String> candidates = bySimpleName.get(simple + ".java");
        if (candidates == null || candidates.isEmpty()) {
            return null;
        }
        String wanted = cls.replace('.', '/') + ".java";
        return candidates.stream().filter(p -> p.endsWith(wanted)).findFirst()
                .orElse(cls.contains(".") ? null : candidates.get(0));
    }
}
