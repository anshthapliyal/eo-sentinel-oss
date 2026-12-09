package com.eo.sentinel.runner.parse;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads exception types, the root cause and application frames out of a record's continuation lines.
 * Proxy frames (CGLIB, AOP, reflection) are skipped when looking for the first application frame, so
 * the same defect keeps the same fingerprint however the call was proxied.
 */
public class StackAnalyzer {

    private static final Pattern EXCEPTION = Pattern.compile(
            "^(Caused by:\\s*|Suppressed:\\s*)?((?:[A-Za-z_$][\\w$]*\\.)+[A-Za-z_$][\\w$]*)(?::\\s?(.*))?$");
    private static final Pattern FRAME = Pattern.compile("^\\s*at\\s+(\\S+)\\((.*)\\)\\s*$");

    /** The part of a trace that matters for grouping and for explaining the failure. */
    public record StackInfo(String rootExceptionType, String rootMessage, String firstAppFrame,
            List<String> frames, List<String> exceptionChain) {

        public boolean hasException() {
            return rootExceptionType != null;
        }
    }

    private final String appPackage;

    public StackAnalyzer(String appPackage) {
        this.appPackage = appPackage;
    }

    public StackInfo analyze(LogEvent event) {
        List<String> chain = new ArrayList<>();
        List<List<String>> blocks = new ArrayList<>();
        List<String> messages = new ArrayList<>();
        List<String> block = null;
        for (String line : event.continuation()) {
            Matcher f = FRAME.matcher(line);
            if (f.matches()) {
                if (block == null) {
                    block = new ArrayList<>();
                    blocks.add(block);
                }
                block.add(f.group(1) + "(" + f.group(2) + ")");
                continue;
            }
            Matcher e = EXCEPTION.matcher(line.trim());
            if (e.matches() && (e.group(1) != null || looksLikeThrowable(e.group(2)))) {
                chain.add(e.group(2));
                messages.add(e.group(3) == null ? "" : e.group(3));
                block = new ArrayList<>();
                blocks.add(block);
            }
        }
        if (chain.isEmpty()) {
            return new StackInfo(null, null, firstAppFrame(blocks), allFrames(blocks), List.of());
        }
        String root = chain.get(chain.size() - 1);
        return new StackInfo(root, messages.get(messages.size() - 1), firstAppFrame(blocks), allFrames(blocks),
                List.copyOf(chain));
    }

    private static boolean looksLikeThrowable(String type) {
        return type.endsWith("Exception") || type.endsWith("Error") || type.endsWith("Throwable");
    }

    private List<String> allFrames(List<List<String>> blocks) {
        List<String> out = new ArrayList<>();
        blocks.forEach(out::addAll);
        return out;
    }

    /** Prefers the root cause's trace (the last block); falls back to earlier blocks. */
    private String firstAppFrame(List<List<String>> blocks) {
        for (int i = blocks.size() - 1; i >= 0; i--) {
            for (String frame : blocks.get(i)) {
                String shortName = appFrameName(frame);
                if (shortName != null) {
                    return shortName;
                }
            }
        }
        return null;
    }

    /** "com.example.shop.service.OrderService.placeOrder(OrderService.java:88)" becomes "OrderService.placeOrder". */
    String appFrameName(String frame) {
        int paren = frame.indexOf('(');
        String qualified = paren < 0 ? frame : frame.substring(0, paren);
        if (!qualified.startsWith(appPackage) || qualified.contains("$$")) {
            return null;
        }
        int lastDot = qualified.lastIndexOf('.');
        if (lastDot < 0) {
            return null;
        }
        String method = qualified.substring(lastDot + 1);
        String cls = qualified.substring(0, lastDot);
        String simple = cls.substring(cls.lastIndexOf('.') + 1);
        int dollar = simple.indexOf('$');
        if (dollar > 0) {
            simple = simple.substring(0, dollar);
        }
        if (method.startsWith("lambda$")) {
            return simple + ".lambda";
        }
        return simple + "." + method;
    }

    /**
     * At most {@code max} frames: every application frame plus the first and last few framework frames,
     * in original order, so the trace stays readable but bounded.
     */
    public List<String> summarise(List<String> frames, int max) {
        if (frames.size() <= max) {
            return frames;
        }
        List<Boolean> keep = new ArrayList<>();
        int kept = 0;
        for (int i = 0; i < frames.size(); i++) {
            boolean app = frames.get(i).startsWith(appPackage) && !frames.get(i).contains("$$");
            boolean edge = i < 3 || i >= frames.size() - 2;
            boolean k = (app || edge) && kept < max;
            keep.add(k);
            if (k) {
                kept++;
            }
        }
        List<String> out = new ArrayList<>();
        for (int i = 0; i < frames.size(); i++) {
            if (keep.get(i)) {
                out.add(frames.get(i));
            }
        }
        return out;
    }
}
