package com.eo.sentinel.runner.source;

import com.eo.sentinel.runner.config.RunnerProperties.Repo;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Decides which commit of each repository was running when the logs were written, and says how it knows.
 * UAT's /actuator/info is preferred (ACTUATOR_INFO); otherwise the head of the configured branch is used
 * (BRANCH_HEAD), so the evidence never pretends to be more exact than it is.
 */
public class SourceResolver {

    public record Resolved(Map<String, String> shas, String source, Map<String, GitRepo> repos) {
    }

    private static final Logger log = LoggerFactory.getLogger(SourceResolver.class);

    private final Map<String, Repo> repositories;
    private final String infoUrl;
    private final JsonMapper mapper;

    public SourceResolver(Map<String, Repo> repositories, String infoUrl, JsonMapper mapper) {
        this.repositories = repositories;
        this.infoUrl = infoUrl;
        this.mapper = mapper;
    }

    public Resolved resolve() {
        Map<String, GitRepo> repos = new LinkedHashMap<>();
        Map<String, String> shas = new LinkedHashMap<>();
        String source = "UNAVAILABLE";
        Optional<String> deployedCommit = infoUrl == null || infoUrl.isBlank() ? Optional.empty() : fetchInfoCommit();
        for (var entry : repositories.entrySet()) {
            GitRepo repo = new GitRepo(Path.of(entry.getValue().path()));
            if (!repo.exists()) {
                log.warn("Repository {} not found at {}: no source context for it", entry.getKey(),
                        entry.getValue().path());
                continue;
            }
            repo.fetch().ifPresent(problem -> log.warn("git fetch failed for {}: {}", entry.getKey(), problem));
            Optional<String> sha = Optional.empty();
            String how = null;
            if (deployedCommit.isPresent()) {
                sha = repo.resolve(deployedCommit.get());
                how = "ACTUATOR_INFO";
            }
            if (sha.isEmpty()) {
                sha = repo.resolve("origin/" + entry.getValue().branch());
                how = "BRANCH_HEAD";
            }
            if (sha.isEmpty()) {
                sha = repo.resolve("HEAD");
                how = "LOCAL_HEAD";
            }
            if (sha.isPresent()) {
                repos.put(entry.getKey(), repo);
                shas.put(entry.getKey(), sha.get());
                source = weakest(source, how);
            }
        }
        return new Resolved(shas, source, repos);
    }

    /** Reports the least exact way any repository was resolved. */
    private static String weakest(String current, String how) {
        int c = rank(current);
        int h = rank(how);
        return "UNAVAILABLE".equals(current) ? how : h > c ? how : current;
    }

    private static int rank(String how) {
        return switch (how) {
            case "ACTUATOR_INFO" -> 1;
            case "BRANCH_HEAD" -> 2;
            case "LOCAL_HEAD" -> 3;
            default -> 0;
        };
    }

    private Optional<String> fetchInfoCommit() {
        try {
            HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
            HttpResponse<String> r = http.send(HttpRequest.newBuilder(URI.create(infoUrl))
                    .timeout(Duration.ofSeconds(15)).GET().build(), HttpResponse.BodyHandlers.ofString());
            if (r.statusCode() != 200) {
                log.warn("{} answered HTTP {}", infoUrl, r.statusCode());
                return Optional.empty();
            }
            JsonNode id = mapper.readTree(r.body()).path("git").path("commit").path("id");
            if (id.path("full").isString()) {
                return Optional.of(id.path("full").asString());
            }
            return id.isString() ? Optional.of(id.asString()) : Optional.empty();
        } catch (java.io.IOException e) {
            log.warn("Cannot read {}: {}", infoUrl, e.getMessage());
            return Optional.empty();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Optional.empty();
        }
    }
}
