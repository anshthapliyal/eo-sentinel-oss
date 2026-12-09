package com.eo.sentinel.runner.source;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * A read-only view of a local clone. Only {@code fetch}, {@code rev-parse}, {@code ls-tree} and
 * {@code show} are ever run: no checkout, no change to the working tree, nothing is pushed. Files are
 * read straight from a commit with {@code git show <sha>:<path>}.
 */
public class GitRepo {

    private static final Set<String> ALLOWED = Set.of("fetch", "rev-parse", "ls-tree", "show");
    private static final int TIMEOUT_SECONDS = 90;

    private final Path dir;

    public GitRepo(Path dir) {
        this.dir = dir;
    }

    public boolean exists() {
        return Files.isDirectory(dir.resolve(".git")) || Files.isRegularFile(dir.resolve(".git"));
    }

    public Path dir() {
        return dir;
    }

    /** Best effort: a failed fetch (offline, no credentials) is reported but never fatal. */
    public Optional<String> fetch() {
        try {
            run(List.of("fetch", "--quiet", "--prune"), 1_000_000);
            return Optional.empty();
        } catch (IOException | IllegalStateException e) {
            return Optional.of(e.getMessage());
        }
    }

    /** Resolves a ref or an abbreviated sha to a full commit sha, or empty when unknown. */
    public Optional<String> resolve(String ref) {
        try {
            String out = new String(run(List.of("rev-parse", "--verify", "--quiet", ref + "^{commit}"), 1000),
                    StandardCharsets.UTF_8).trim();
            return out.isEmpty() ? Optional.empty() : Optional.of(out);
        } catch (IOException | IllegalStateException e) {
            return Optional.empty();
        }
    }

    public List<String> listFiles(String sha) throws IOException {
        byte[] out = run(List.of("ls-tree", "-r", "--name-only", sha), 20_000_000);
        List<String> files = new ArrayList<>();
        for (String line : new String(out, StandardCharsets.UTF_8).split("\n")) {
            if (!line.isBlank()) {
                files.add(line.trim());
            }
        }
        return files;
    }

    /** File content at a commit, truncated to {@code maxBytes}. */
    public String show(String sha, String path, int maxBytes) throws IOException {
        byte[] out = run(List.of("show", sha + ":" + path), maxBytes);
        return new String(out, StandardCharsets.UTF_8);
    }

    private byte[] run(List<String> args, int maxBytes) throws IOException {
        if (!ALLOWED.contains(args.get(0))) {
            throw new IllegalStateException("git " + args.get(0) + " is not allowed");
        }
        List<String> cmd = new ArrayList<>();
        cmd.add("git");
        cmd.add("-C");
        cmd.add(dir.toString());
        cmd.addAll(args);
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.environment().put("GIT_TERMINAL_PROMPT", "0");
        pb.redirectErrorStream(false);
        Process p = pb.start();
        try {
            byte[] stdout = readUpTo(p.getInputStream(), maxBytes);
            if (!p.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                throw new IllegalStateException("git " + args.get(0) + " timed out");
            }
            if (p.exitValue() != 0) {
                String err = new String(p.getErrorStream().readNBytes(2000), StandardCharsets.UTF_8).trim();
                throw new IllegalStateException("git " + args.get(0) + " failed: " + err);
            }
            return stdout;
        } catch (InterruptedException e) {
            p.destroyForcibly();
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted", e);
        }
    }

    private static byte[] readUpTo(InputStream in, int max) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        // Keep draining after the cap: stopping early would leave git blocked writing to a full pipe.
        while ((n = in.read(buf)) > 0) {
            int room = max - out.size();
            if (room > 0) {
                out.write(buf, 0, Math.min(n, room));
            }
        }
        return out.toByteArray();
    }
}
