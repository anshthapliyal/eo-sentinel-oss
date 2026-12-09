package com.eo.sentinel.runner.workspace;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** An investigation workspace on disk: the folder Claude Code works in for one job. */
public record Workspace(Path dir, UUID jobId) {

    public static final String RESULT_FILE = "investigation-result.json";

    public Path file(String name) {
        return dir.resolve(name);
    }

    public Path resultFile() {
        return dir.resolve(RESULT_FILE);
    }

    public JsonNode readJson(JsonMapper mapper, String name) throws IOException {
        return mapper.readTree(Files.readString(file(name), StandardCharsets.UTF_8));
    }

    /** Fingerprints of the incidents this workspace asks Claude to analyse. */
    public Set<String> analysedFingerprints(JsonMapper mapper) throws IOException {
        Set<String> out = new TreeSet<>();
        for (JsonNode n : readJson(mapper, "incidents.json").path("incidents")) {
            if (n.path("analyse").asBoolean(false)) {
                out.add(n.path("fingerprint").asString());
            }
        }
        return out;
    }

    /** Evidence ids (L... and S...) that exist in this workspace. */
    public Set<String> evidenceIds(JsonMapper mapper) throws IOException {
        Set<String> out = new TreeSet<>();
        for (JsonNode n : readJson(mapper, "incidents.json").path("incidents")) {
            n.path("evidence").forEach(e -> out.add(e.asString()));
        }
        for (JsonNode n : readJson(mapper, "source/index.json").path("files")) {
            out.add(n.path("id").asString());
        }
        return out;
    }
}
