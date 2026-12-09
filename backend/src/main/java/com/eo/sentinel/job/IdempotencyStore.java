package com.eo.sentinel.job;

import com.eo.sentinel.common.ApiException;
import com.eo.sentinel.common.Json;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/** Stores the response of a runner write so a retry with the same Idempotency-Key gets the same answer. */
@Component
public class IdempotencyStore {

    private final JdbcClient jdbc;
    private final Json json;

    public IdempotencyStore(JdbcClient jdbc, Json json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    public static String requireKey(String key) {
        if (key == null || key.isBlank() || key.length() > 100) {
            throw ApiException.badRequest("IDEMPOTENCY_KEY_REQUIRED",
                    "An Idempotency-Key header (1 to 100 characters) is required");
        }
        return key;
    }

    public Optional<JsonNode> find(UUID jobId, String key, String endpoint) {
        return jdbc.sql("select endpoint, response::text as response from idempotency_keys where job_id = ? and key = ?")
                .params(jobId, key).query((rs, i) -> new String[] {rs.getString("endpoint"), rs.getString("response")})
                .optional().map(row -> {
                    if (!row[0].equals(endpoint)) {
                        throw ApiException.conflict("IDEMPOTENCY_KEY_REUSED",
                                "This Idempotency-Key was already used for a different operation");
                    }
                    return json.read(row[1]);
                });
    }

    public void save(UUID jobId, String key, String endpoint, Object response) {
        jdbc.sql("insert into idempotency_keys (job_id, key, endpoint, response) values (?, ?, ?, ?::jsonb) "
                + "on conflict do nothing").params(jobId, key, endpoint, json.write(response)).update();
    }
}
