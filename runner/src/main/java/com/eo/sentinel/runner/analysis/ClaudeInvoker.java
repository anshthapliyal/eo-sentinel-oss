package com.eo.sentinel.runner.analysis;

import com.eo.sentinel.runner.workspace.Workspace;
import java.io.IOException;
import java.time.Duration;
import tools.jackson.databind.JsonNode;

/** Runs Claude Code on a workspace. An interface so tests can fake it and the real run stays swappable. */
public interface ClaudeInvoker {

    /**
     * @param structured the schema-constrained result Claude produced
     * @param rawOutput  the CLI's stdout, kept for diagnosis (never contains more than the result)
     */
    record Result(JsonNode structured, String rawOutput) {
    }

    class ClaudeException extends RuntimeException {
        public ClaudeException(String message) {
            super(message);
        }

        public ClaudeException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    Result run(Workspace workspace, String prompt, String schemaJson, Duration timeout) throws IOException;
}
