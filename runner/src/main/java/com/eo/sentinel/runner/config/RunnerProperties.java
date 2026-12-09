package com.eo.sentinel.runner.config;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * All runner settings. Defaults live in application.yml; machine-specific values go in
 * {@code runner.yml} and secrets in {@code runner-secrets.properties}, both under the runner home folder.
 */
@ConfigurationProperties(prefix = "runner")
public record RunnerProperties(Backend backend, Grafana grafana, Source source, Paths paths, Claude claude,
        Daemon daemon, Daily daily) {

    /** The hosted EO Sentinel backend. {@code apiKey} is the runner key created in the dashboard. */
    public record Backend(String baseUrl, String apiKey, int timeoutSeconds) {
    }

    /** Grafana reached over the VPN; Loki is read through the data-source proxy with a Viewer token. */
    public record Grafana(String baseUrl, String token, String datasourceUid, int timeoutSeconds, int pageSize,
            int maxLines, long maxBytes, int chunkHours) {
    }

    /** Local clones the runner reads source from (it only runs git fetch, rev-parse, ls-tree and show). */
    public record Source(String appPackage, String infoUrl, Map<String, Repo> repositories, int maxFiles,
            long maxTotalBytes, long maxFileBytes) {
    }

    public record Repo(String path, String branch) {
    }

    public record Paths(String home, String workspaces) {
        public Path workspacesDir() {
            return Path.of(workspaces);
        }
    }

    public record Claude(String executable, int timeoutMinutes, int maxIncidents, List<String> extraArgs) {
    }

    /**
     * {@code autoAnalyse}: run Claude Code on each job as soon as its evidence is collected (and, at start-up,
     * on jobs this machine collected earlier). A failed analysis is retried after {@code analysisRetryMinutes},
     * at most {@code analysisMaxAttempts} times per daemon run.
     */
    public record Daemon(int pollSeconds, int idlePollSeconds, int heartbeatSeconds, boolean autoAnalyse,
            int analysisRetryMinutes, int analysisMaxAttempts) {
    }

    /**
     * The {@code daily} command. Each attempt first wakes the backend (polling its health every
     * {@code wakeCheckSeconds} for up to {@code wakeMinutes}); an unfinished attempt is tried again after
     * {@code retryMinutes}, up to {@code attempts} attempts in all.
     */
    public record Daily(int attempts, int retryMinutes, int wakeMinutes, int wakeCheckSeconds) {
    }
}
