package com.eo.sentinel.runner.analysis;

import com.eo.sentinel.runner.workspace.Workspace;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Runs {@code claude -p} headless in the workspace with read-only tools:
 * Read, Grep and Glob only; shell, edit, write and web tools are denied; nothing is persisted.
 * The result is constrained by the JSON schema, so the structured answer comes back ready to validate.
 */
public class ProcessClaudeInvoker implements ClaudeInvoker {

    private static final int MAX_OUTPUT = 4_000_000;

    private final String executable;
    private final List<String> extraArgs;
    private final JsonMapper mapper;

    public ProcessClaudeInvoker(String executable, List<String> extraArgs, JsonMapper mapper) {
        this.executable = locate(executable);
        this.extraArgs = extraArgs == null ? List.of() : extraArgs;
        this.mapper = mapper;
    }

    /**
     * On Windows an npm install puts a claude.cmd shim on PATH that Java cannot start directly; the shim
     * launches a native claude.exe next to it under node_modules, which can be started with exact quoting.
     */
    static String locate(String configured) {
        Path asPath = Path.of(configured);
        if (Files.isRegularFile(asPath) || asPath.getNameCount() > 1) {
            return configured;
        }
        String pathVar = System.getenv("PATH");
        if (pathVar == null) {
            return configured;
        }
        for (String dir : pathVar.split(java.io.File.pathSeparator)) {
            if (dir.isBlank()) {
                continue;
            }
            Path exe = Path.of(dir, configured + ".exe");
            if (Files.isRegularFile(exe)) {
                return exe.toString();
            }
            Path cmd = Path.of(dir, configured + ".cmd");
            if (Files.isRegularFile(cmd)) {
                Path native_ = Path.of(dir, "node_modules", "@anthropic-ai", "claude-code", "bin", "claude.exe");
                if (Files.isRegularFile(native_)) {
                    return native_.toString();
                }
            }
            Path plain = Path.of(dir, configured);
            if (Files.isRegularFile(plain) && !System.getProperty("os.name", "").toLowerCase().contains("win")) {
                return plain.toString();
            }
        }
        return configured;
    }

    @Override
    public Result run(Workspace workspace, String prompt, String schemaJson, Duration timeout) throws IOException {
        List<String> cmd = new ArrayList<>();
        cmd.add(executable);
        cmd.add("-p");
        cmd.add(prompt);
        cmd.add("--output-format");
        cmd.add("json");
        cmd.add("--json-schema");
        cmd.add(forClaude(schemaJson));
        cmd.add("--allowedTools");
        cmd.add("Read,Grep,Glob");
        cmd.add("--disallowedTools");
        cmd.add("Bash,Edit,Write,NotebookEdit,WebFetch,WebSearch");
        cmd.add("--no-session-persistence");
        cmd.addAll(extraArgs);
        if (isWindows()) {
            // Java does not escape embedded double quotes for native executables on Windows, which would turn
            // the JSON schema into invalid JSON. Quote every argument the way the Windows runtime expects.
            for (int i = 1; i < cmd.size(); i++) {
                cmd.set(i, windowsQuote(cmd.get(i)));
            }
        }
        ProcessBuilder pb = new ProcessBuilder(cmd).directory(workspace.dir().toFile());
        Process p;
        try {
            p = pb.start();
        } catch (IOException e) {
            throw new ClaudeException("Cannot start '" + executable + "'. Is Claude Code installed and on PATH? "
                    + e.getMessage(), e);
        }
        p.getOutputStream().close();
        CompletableFuture<byte[]> out = CompletableFuture.supplyAsync(() -> read(p.getInputStream()));
        CompletableFuture<byte[]> err = CompletableFuture.supplyAsync(() -> read(p.getErrorStream()));
        try {
            if (!p.waitFor(timeout.toSeconds(), TimeUnit.SECONDS)) {
                p.destroyForcibly();
                throw new ClaudeException("Claude did not finish within " + timeout.toMinutes() + " minutes");
            }
            String stdout = new String(out.get(10, TimeUnit.SECONDS), StandardCharsets.UTF_8);
            String stderr = new String(err.get(10, TimeUnit.SECONDS), StandardCharsets.UTF_8);
            if (p.exitValue() != 0) {
                throw new ClaudeException("Claude exited with code " + p.exitValue() + ": "
                        + failureReason(stdout, stderr));
            }
            return new Result(extract(stdout), stdout);
        } catch (InterruptedException e) {
            p.destroyForcibly();
            Thread.currentThread().interrupt();
            throw new ClaudeException("Interrupted while waiting for Claude", e);
        } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException e) {
            throw new ClaudeException("Could not read Claude's output", e);
        }
    }

    /**
     * A readable reason for a failed run: the CLI reports errors as JSON on stdout ("result" holds the text),
     * so that text is shown instead of the raw payload, with a hint for the common sign-in problem.
     */
    public String failureReason(String stdout, String stderr) {
        String reason = null;
        try {
            JsonNode root = mapper.readTree(stdout);
            if (root.path("result").isString()) {
                reason = root.path("result").asString();
            }
        } catch (RuntimeException ignored) {
            // not JSON: fall back to stderr or the raw text below
        }
        if (reason == null || reason.isBlank()) {
            reason = abbreviate(stderr.isBlank() ? stdout : stderr);
        }
        String lower = reason.toLowerCase();
        if (lower.contains("authenticate") || lower.contains("oauth") || lower.contains("not logged in")
                || lower.contains("log in") || lower.contains("login")) {
            reason += " To fix this, open a terminal on the runner machine, run `claude` and sign in "
                    + "(type /login), then run the analysis again.";
        }
        return reason;
    }

    /**
     * Claude Code's schema validator does not know the draft 2020-12 meta-schema URL, so a schema that names
     * it via "$schema" is rejected. The meta keys are dropped here; the rules themselves are unchanged.
     */
    public String forClaude(String schemaJson) {
        JsonNode node = mapper.readTree(schemaJson);
        if (node instanceof tools.jackson.databind.node.ObjectNode obj) {
            obj.remove("$schema");
            obj.remove("$id");
            return obj.toString();
        }
        return schemaJson;
    }

    static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase().contains("win");
    }

    /**
     * Quotes one argument for the Windows command line (the CommandLineToArgvW rules): wrap in double quotes,
     * escape each embedded quote with a backslash, and double any backslashes that precede a quote or the end.
     */
    public static String windowsQuote(String arg) {
        StringBuilder sb = new StringBuilder("\"");
        int backslashes = 0;
        for (char c : arg.toCharArray()) {
            if (c == '\\') {
                backslashes++;
            } else if (c == '"') {
                sb.append("\\".repeat(backslashes * 2 + 1)).append('"');
                backslashes = 0;
            } else {
                sb.append("\\".repeat(backslashes)).append(c);
                backslashes = 0;
            }
        }
        sb.append("\\".repeat(backslashes * 2)).append('"');
        return sb.toString();
    }

    /** The structured result is in "structured_output"; some versions return it as JSON text in "result". */
    public JsonNode extract(String stdout) {
        JsonNode root;
        try {
            root = mapper.readTree(stdout);
        } catch (RuntimeException e) {
            throw new ClaudeException("Claude's output was not JSON: " + abbreviate(stdout), e);
        }
        if (root.path("is_error").asBoolean(false)) {
            throw new ClaudeException("Claude reported an error: " + abbreviate(root.path("result").asString("")));
        }
        JsonNode structured = root.path("structured_output");
        if (structured.isObject()) {
            return structured;
        }
        String text = root.path("result").asString("").trim();
        if (text.startsWith("```")) {
            text = text.replaceFirst("^```(?:json)?\\s*", "").replaceFirst("\\s*```$", "");
        }
        try {
            JsonNode parsed = mapper.readTree(text);
            if (parsed.isObject()) {
                return parsed;
            }
        } catch (RuntimeException ignored) {
            // fall through to the error below
        }
        throw new ClaudeException("Claude returned no structured result: " + abbreviate(stdout));
    }

    private static byte[] read(InputStream in) {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                if (out.size() < MAX_OUTPUT) {
                    out.write(buf, 0, Math.min(n, MAX_OUTPUT - out.size()));
                }
            }
            return out.toByteArray();
        } catch (IOException e) {
            return new byte[0];
        }
    }

    private static String abbreviate(String s) {
        return s.length() > 600 ? s.substring(0, 600) + "..." : s;
    }
}
