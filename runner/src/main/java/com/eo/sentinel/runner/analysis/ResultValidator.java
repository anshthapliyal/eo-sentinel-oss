package com.eo.sentinel.runner.analysis;

import com.eo.sentinel.runner.workspace.Workspace;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Checks a result before it is submitted: the schema, then the facts only this machine can check
 * (the job id, that every fingerprint is one of the analysed incidents, and that every cited evidence id
 * exists in the workspace). The backend validates again and has the final say.
 */
public class ResultValidator {

    private final JsonMapper mapper;

    public ResultValidator(JsonMapper mapper) {
        this.mapper = mapper;
    }

    public List<String> validate(JsonNode result, String schemaJson, Workspace workspace) throws IOException {
        List<String> errors = new ArrayList<>(MiniJsonSchema.validate(mapper.readTree(schemaJson), result));
        if (!errors.isEmpty()) {
            return errors;
        }
        if (!workspace.jobId().toString().equals(result.path("jobId").asString())) {
            errors.add("jobId does not match this job");
        }
        Set<String> analysed = workspace.analysedFingerprints(mapper);
        Set<String> evidence = workspace.evidenceIds(mapper);
        Set<String> seen = new HashSet<>();
        int i = 0;
        for (JsonNode f : result.path("findings")) {
            String at = "findings[" + i++ + "]";
            String fp = f.path("fingerprint").asString();
            if (!analysed.contains(fp)) {
                errors.add(at + ".fingerprint is not one of the incidents to analyse");
            }
            if (!seen.add(fp)) {
                errors.add(at + ".fingerprint appears more than once");
            }
            for (JsonNode ev : f.path("rootCause").path("evidence")) {
                if (!evidence.contains(ev.path("id").asString())) {
                    errors.add(at + ".rootCause.evidence cites " + ev.path("id").asString()
                            + ", which does not exist in this workspace");
                }
            }
        }
        return errors;
    }
}
