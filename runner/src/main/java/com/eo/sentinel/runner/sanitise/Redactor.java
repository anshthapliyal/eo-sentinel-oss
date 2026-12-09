package com.eo.sentinel.runner.sanitise;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Masks personal and secret data before anything is written to a workspace or sent to the backend.
 * It counts what it masked, per type, so a job can report redaction volumes.
 * Not thread safe: use one instance per job.
 */
public class Redactor {

    private record Rule(String type, Pattern pattern, String replacement, boolean sensitive) {
    }

    private static final List<Rule> RULES = List.of(
            new Rule("PEM", Pattern.compile("-----BEGIN [A-Z ]+-----[\\s\\S]*?-----END [A-Z ]+-----"), "<PEM>", true),
            new Rule("JWT", Pattern.compile("\\beyJ[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]*"), "<JWT>", false),
            new Rule("AUTH_HEADER", Pattern.compile(
                    "(?i)\\b(Authorization|Cookie|Set-Cookie)(\\s*[:=]\\s*)[^\\r\\n]+"), "$1$2<REDACTED>", false),
            new Rule("BEARER", Pattern.compile("(?i)\\bBearer\\s+[A-Za-z0-9._~+/=-]+"), "Bearer <REDACTED>", false),
            new Rule("SECRET", Pattern.compile(
                    "(?i)\\b(password|passwd|pwd|secret|token|api[_-]?key|access[_-]?key|client[_-]?secret)\\b"
                            + "(\\s*[=:]\\s*)(\"[^\"]*\"|'[^']*'|[^\\s,;&}\\]]+)"), "$1$2<REDACTED>", true),
            new Rule("EMAIL", Pattern.compile("[A-Za-z0-9._%+-]+@[A-Za-z0-9-]+(?:\\.[A-Za-z0-9-]+)*\\.[A-Za-z]{2,}"),
                    "<EMAIL>", false),
            new Rule("IP", Pattern.compile("\\b(?:(?:25[0-5]|2[0-4]\\d|1?\\d?\\d)\\.){3}(?:25[0-5]|2[0-4]\\d|1?\\d?\\d)\\b"),
                    "<IP>", false),
            new Rule("USER_SESSION_ID", Pattern.compile("(?i)\\b(user[_-]?id|session[_-]?id)(\\s*=\\s*)[^\\s,;\\]]+"),
                    "$1$2<ID>", false),
            new Rule("ID_NUMBER", Pattern.compile("(?<![\\d.])\\d{12}(?![\\d.])"), "<ID_NUMBER>", false),
            new Rule("PHONE", Pattern.compile("(?<![\\d.])(?:\\+?91[- ]?)?[6-9]\\d{9}(?![\\d.])"), "<PHONE>", false));

    private final Map<String, Integer> counts = new LinkedHashMap<>();
    private boolean sensitiveDetected;

    public String redact(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        String s = text;
        for (Rule rule : RULES) {
            Matcher m = rule.pattern().matcher(s);
            int n = 0;
            StringBuilder out = new StringBuilder();
            while (m.find()) {
                n++;
                m.appendReplacement(out, rule.replacement());
            }
            if (n > 0) {
                m.appendTail(out);
                s = out.toString();
                counts.merge(rule.type(), n, Integer::sum);
                if (rule.sensitive()) {
                    sensitiveDetected = true;
                }
            }
        }
        return s;
    }

    /** Masked-item counts by type, for the job record. */
    public Map<String, Integer> counts() {
        return Map.copyOf(counts);
    }

    /** True when a key block or a password/secret/token assignment was found (raises a job event). */
    public boolean sensitiveDetected() {
        return sensitiveDetected;
    }
}
