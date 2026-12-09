package com.eo.sentinel.finding;

import com.eo.sentinel.common.ApiException;
import com.eo.sentinel.common.Json;
import com.eo.sentinel.incident.IncidentService;
import com.eo.sentinel.job.JobModels.LockedJob;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;

/**
 * Validates an investigation result and stores it as findings and suggested fixes. The backend has the
 * final say on validity: the runner validates first, but nothing it sends is trusted.
 */
@Service
public class FindingService {

    public static final String SCHEMA_VERSION = "1";
    private static final int MAX_PAYLOAD_CHARS = 262_144;
    private static final Set<String> SEVERITIES = Set.of("CRITICAL", "HIGH", "MEDIUM", "LOW");
    private static final Set<String> CATEGORIES =
            Set.of("BACKEND", "FRONTEND", "INFRASTRUCTURE", "DATA", "EXTERNAL", "UNKNOWN");
    private static final Set<String> CONFIDENCES = Set.of("HIGH", "MEDIUM", "LOW", "INSUFFICIENT_EVIDENCE");
    private static final Set<String> PRIORITIES = Set.of("HIGH", "MEDIUM", "LOW");

    private final JdbcClient jdbc;
    private final Json json;
    private final IncidentService incidents;

    public FindingService(JdbcClient jdbc, Json json, IncidentService incidents) {
        this.jdbc = jdbc;
        this.json = json;
        this.incidents = incidents;
    }

    /** Returns the number of findings stored; throws 422 listing every problem otherwise. */
    @Transactional
    public int store(LockedJob job, JsonNode result) {
        List<String> errors = new ArrayList<>();
        if (result == null || !result.isObject()) {
            throw invalid(List.of("The result must be a JSON object"));
        }
        if (json.write(result).length() > MAX_PAYLOAD_CHARS) {
            throw invalid(List.of("The result is larger than " + MAX_PAYLOAD_CHARS + " characters"));
        }
        if (!SCHEMA_VERSION.equals(text(result, "schemaVersion"))) {
            errors.add("schemaVersion must be \"" + SCHEMA_VERSION + "\"");
        }
        if (!job.id().toString().equals(text(result, "jobId"))) {
            errors.add("jobId does not match this job");
        }
        JsonNode findings = result.get("findings");
        if (findings == null || !findings.isArray()) {
            errors.add("findings must be an array");
            throw invalid(errors);
        }
        if (findings.size() > 100) {
            errors.add("at most 100 findings are accepted");
        }
        record Checked(UUID incidentId, JsonNode node) {
        }
        List<Checked> checked = new ArrayList<>();
        Set<String> seen = new java.util.HashSet<>();
        for (int i = 0; i < findings.size() && i < 100; i++) {
            JsonNode f = findings.get(i);
            String at = "findings[" + i + "]";
            String fp = text(f, "fingerprint");
            if (fp == null || fp.length() != 64) {
                errors.add(at + ".fingerprint must be a 64-character fingerprint");
                continue;
            }
            if (!seen.add(fp)) {
                errors.add(at + ": duplicate finding for fingerprint " + fp);
                continue;
            }
            UUID incidentId = incidents.incidentInJob(job.id(), fp).orElse(null);
            if (incidentId == null) {
                errors.add(at + ": fingerprint " + fp + " does not belong to this job");
            }
            require(errors, at + ".severity", text(f, "severity"), SEVERITIES);
            require(errors, at + ".category", text(f, "category"), CATEGORIES);
            requireText(errors, at + ".summary", text(f, "summary"), 4000);
            JsonNode rc = f.get("rootCause");
            if (rc == null || !rc.isObject()) {
                errors.add(at + ".rootCause is required");
            } else {
                requireText(errors, at + ".rootCause.description", text(rc, "description"), 4000);
                require(errors, at + ".rootCause.confidence", text(rc, "confidence"), CONFIDENCES);
            }
            JsonNode review = f.get("requiresHumanReview");
            if (review == null || !review.isBoolean() || !review.asBoolean()) {
                errors.add(at + ".requiresHumanReview must be true");
            }
            JsonNode recs = f.get("recommendations");
            if (recs != null) {
                if (!recs.isArray() || recs.size() > 10) {
                    errors.add(at + ".recommendations must be an array of at most 10 items");
                } else {
                    for (int r = 0; r < recs.size(); r++) {
                        String rat = at + ".recommendations[" + r + "]";
                        requireText(errors, rat + ".description", text(recs.get(r), "description"), 2000);
                        require(errors, rat + ".priority", text(recs.get(r), "priority"), PRIORITIES);
                    }
                }
            }
            if (incidentId != null) {
                checked.add(new Checked(incidentId, f));
            }
        }
        if (!errors.isEmpty()) {
            throw invalid(errors);
        }
        jdbc.sql("delete from investigation_findings where job_id = ?").param(job.id()).update();
        for (Checked c : checked) {
            JsonNode f = c.node();
            JsonNode rc = f.get("rootCause");
            UUID findingId = jdbc.sql("""
                    insert into investigation_findings (job_id, incident_id, schema_version, summary,
                        suggested_severity, category, root_cause, confidence, payload)
                    values (?, ?, ?, ?, ?, ?, ?::jsonb, ?, ?::jsonb) returning id
                    """).params(job.id(), c.incidentId(), SCHEMA_VERSION, text(f, "summary"), text(f, "severity"),
                    text(f, "category"), json.write(rc), text(rc, "confidence"), json.write(f))
                    .query(UUID.class).single();
            JsonNode recs = f.get("recommendations");
            if (recs != null) {
                for (int r = 0; r < recs.size(); r++) {
                    JsonNode rec = recs.get(r);
                    jdbc.sql("""
                            insert into suggested_fixes (finding_id, description, priority, rationale, sort_order)
                            values (?, ?, ?, ?, ?)
                            """).params(findingId, text(rec, "description"), text(rec, "priority"),
                            text(rec, "rationale"), r).update();
                }
            }
            String category = text(f, "category");
            jdbc.sql("update incidents set category = ?, updated_at = now() where id = ? and category = 'UNKNOWN'")
                    .params(category, c.incidentId()).update();
        }
        return checked.size();
    }

    private static String text(JsonNode node, String field) {
        if (node == null) {
            return null;
        }
        JsonNode v = node.get(field);
        return v == null || v.isNull() ? null : v.asString();
    }

    private static void require(List<String> errors, String path, String value, Set<String> allowed) {
        if (value == null || !allowed.contains(value)) {
            errors.add(path + " must be one of " + allowed);
        }
    }

    private static void requireText(List<String> errors, String path, String value, int max) {
        if (value == null || value.isBlank()) {
            errors.add(path + " is required");
        } else if (value.length() > max) {
            errors.add(path + " is longer than " + max + " characters");
        }
    }

    private static ApiException invalid(List<String> errors) {
        return new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_RESULT",
                "The investigation result failed validation", errors);
    }
}
