package com.eo.sentinel.runner.job;

import static org.assertj.core.api.Assertions.assertThat;

import com.eo.sentinel.runner.Fixtures;
import com.eo.sentinel.runner.TestServer;
import com.eo.sentinel.runner.TestServer.Reply;
import com.eo.sentinel.runner.analysis.ClaudeInvoker;
import com.eo.sentinel.runner.analysis.ClaudeInvoker.ClaudeException;
import com.eo.sentinel.runner.analysis.MiniJsonSchema;
import com.eo.sentinel.runner.analysis.ProcessClaudeInvoker;
import com.eo.sentinel.runner.analysis.ResultValidator;
import com.eo.sentinel.runner.client.BackendClient;
import com.eo.sentinel.runner.group.EventGrouper;
import com.eo.sentinel.runner.group.IncidentGroup;
import com.eo.sentinel.runner.parse.LogParser;
import com.eo.sentinel.runner.parse.StackAnalyzer;
import com.eo.sentinel.runner.sanitise.Redactor;
import com.eo.sentinel.runner.workspace.Workspace;
import com.eo.sentinel.runner.workspace.WorkspaceBuilder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class AnalysisTest {

    static final String FP = "a".repeat(64);

    private final JsonMapper mapper = JsonMapper.builder().build();

    @TempDir
    Path tmp;

    UUID jobId = UUID.randomUUID();
    String schema;
    Workspace workspace;

    @BeforeEach
    void buildWorkspace() throws Exception {
        try (var in = getClass().getResourceAsStream("/investigation-result-v1.json")) {
            schema = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        var parsed = new LogParser().parse(Fixtures.lines(Fixtures.npeRequest("t1", 7)));
        List<IncidentGroup> groups = new EventGrouper(new StackAnalyzer("com.example.shop"), new Redactor())
                .group(parsed.events());
        groups.get(0).fingerprint(FP);
        workspace = new WorkspaceBuilder(tmp, mapper).build(new WorkspaceBuilder.Input(jobId, "UAT",
                Fixtures.BASE.minusSeconds(3600), Fixtures.BASE.plusSeconds(3600), Map.of(), "BRANCH_HEAD", 10, 0,
                Map.of(), groups, Set.of(), List.of(), schema, 15));
    }

    private String result(String fingerprint, String evidenceId, boolean review) {
        return """
                {"schemaVersion": "1", "jobId": "%s", "findings": [{
                  "fingerprint": "%s", "severity": "HIGH", "category": "BACKEND",
                  "summary": "Order is null", "requiresHumanReview": %s,
                  "rootCause": {"description": "No null check", "confidence": "MEDIUM",
                                "evidence": [{"id": "%s"}]},
                  "recommendations": [{"description": "Guard", "priority": "HIGH"}]}]}
                """.formatted(jobId, fingerprint, review, evidenceId);
    }

    private JsonNode json(String s) {
        return mapper.readTree(s);
    }

    /** Fake Claude that returns the queued results in order. */
    private static final class FakeClaude implements ClaudeInvoker {
        final List<Object> queue = new ArrayList<>();
        final List<String> prompts = new ArrayList<>();
        int calls;

        @Override
        public Result run(Workspace ws, String prompt, String schemaJson, Duration timeout) {
            calls++;
            prompts.add(prompt);
            Object next = queue.remove(0);
            if (next instanceof RuntimeException e) {
                throw e;
            }
            return new Result((JsonNode) next, "");
        }
    }

    private AnalysisService service(TestServer server, ClaudeInvoker claude) {
        BackendClient backend = new BackendClient(server.url(), "k", Duration.ofSeconds(5), mapper, new long[] {1});
        return new AnalysisService(backend, claude, new ResultValidator(mapper), tmp, mapper, Duration.ofMinutes(1), 45);
    }

    // ------------------------------------------------------------------ validation

    @Test
    void validatorAcceptsAGoodResultAndExplainsBadOnes() throws Exception {
        ResultValidator v = new ResultValidator(mapper);

        assertThat(v.validate(json(result(FP, "L1", true)), schema, workspace)).isEmpty();
        assertThat(v.validate(json(result(FP, "L1", false)), schema, workspace)).anyMatch(e -> e.contains("requiresHumanReview"));
        assertThat(v.validate(json(result("b".repeat(64), "L1", true)), schema, workspace))
                .anyMatch(e -> e.contains("not one of the incidents"));
        assertThat(v.validate(json(result(FP, "L99", true)), schema, workspace)).anyMatch(e -> e.contains("L99"));
        assertThat(v.validate(json(result(FP, "L1", true).replace(jobId.toString(), UUID.randomUUID().toString())),
                schema, workspace)).anyMatch(e -> e.contains("jobId"));
    }

    @Test
    void schemaCatchesTypeEnumPatternAndUnknownProperties() throws Exception {
        JsonNode s = json(schema);

        assertThat(MiniJsonSchema.validate(s, json("{\"schemaVersion\":\"2\",\"jobId\":\"j\",\"findings\":[]}")))
                .anyMatch(e -> e.contains("schemaVersion"));
        assertThat(MiniJsonSchema.validate(s, json("{\"schemaVersion\":\"1\",\"jobId\":\"j\"}")))
                .anyMatch(e -> e.contains("findings is required"));
        assertThat(MiniJsonSchema.validate(s, json("{\"schemaVersion\":\"1\",\"jobId\":\"j\",\"findings\":[],\"extra\":1}")))
                .anyMatch(e -> e.contains("extra"));
        assertThat(MiniJsonSchema.validate(s, json(result("short", "L1", true)))).anyMatch(e -> e.contains("fingerprint"));
        assertThat(MiniJsonSchema.validate(s, json(result(FP, "X1", true)))).anyMatch(e -> e.contains("evidence"));
        assertThat(MiniJsonSchema.validate(s, json(result(FP, "L1", true).replace("HIGH", "SEVERE"))))
                .anyMatch(e -> e.contains("severity"));
    }

    // ------------------------------------------------------------------ analyze

    @Test
    void analyzeRunsClaudeValidatesAndSubmits() throws Exception {
        FakeClaude claude = new FakeClaude();
        claude.queue.add(json(result(FP, "L1", true)));
        try (TestServer server = new TestServer(r -> r.pathAndQuery().endsWith("/complete")
                ? Reply.ok("{\"status\":\"COMPLETED\",\"findings\":1}") : Reply.ok("{}"))) {

            AnalysisService.Outcome o = service(server, claude).analyze(jobId);

            assertThat(o.success()).isTrue();
            assertThat(o.message()).contains("1 findings");
            assertThat(server.requestsTo("/api/runner/jobs/" + jobId + "/analysis/start")).hasSize(1);
            var complete = server.requestsTo("/api/runner/jobs/" + jobId + "/complete").get(0);
            assertThat(complete.idempotencyKey()).startsWith("complete-");
            assertThat(complete.body()).contains(FP);
            assertThat(workspace.resultFile()).exists();
            assertThat(claude.prompts.get(0)).contains("Investigate the incidents");
        }
    }

    @Test
    void analyzeRetriesOnceWithTheValidationErrorsThenSucceeds() throws Exception {
        FakeClaude claude = new FakeClaude();
        claude.queue.add(json(result(FP, "L99", true)));
        claude.queue.add(json(result(FP, "L1", true)));
        try (TestServer server = new TestServer(r -> r.pathAndQuery().endsWith("/complete")
                ? Reply.ok("{\"findings\":1}") : Reply.ok("{}"))) {

            AnalysisService.Outcome o = service(server, claude).analyze(jobId);

            assertThat(o.success()).isTrue();
            assertThat(claude.calls).isEqualTo(2);
            assertThat(claude.prompts.get(1)).contains("failed validation").contains("L99");
        }
    }

    @Test
    void analyzeHandsTheJobBackWhenTheResultStaysInvalid() throws Exception {
        FakeClaude claude = new FakeClaude();
        claude.queue.add(json(result(FP, "L99", true)));
        claude.queue.add(json(result(FP, "L98", true)));
        try (TestServer server = new TestServer(r -> Reply.ok("{}"))) {

            AnalysisService.Outcome o = service(server, claude).analyze(jobId);

            assertThat(o.success()).isFalse();
            assertThat(server.requestsTo("/api/runner/jobs/" + jobId + "/complete")).isEmpty();
            var fail = server.requestsTo("/api/runner/jobs/" + jobId + "/fail").get(0);
            assertThat(fail.body()).contains("RESULT_INVALID").contains("L98");
        }
    }

    @Test
    void analyzeReportsClaudeFailuresAndKeepsTheJobReviewable() throws Exception {
        FakeClaude claude = new FakeClaude();
        claude.queue.add(new ClaudeException("Claude did not finish within 15 minutes"));
        try (TestServer server = new TestServer(r -> Reply.ok("{}"))) {

            AnalysisService.Outcome o = service(server, claude).analyze(jobId);

            assertThat(o.success()).isFalse();
            assertThat(server.requestsTo("/api/runner/jobs/" + jobId + "/fail").get(0).body()).contains("CLAUDE_FAILED");
        }
    }

    @Test
    void analyzeRefusesAJobWithoutALocalWorkspace() throws Exception {
        try (TestServer server = new TestServer(r -> Reply.ok("{}"))) {
            AnalysisService.Outcome o = service(server, new FakeClaude()).analyze(UUID.randomUUID());

            assertThat(o.success()).isFalse();
            assertThat(o.message()).contains("No workspace");
            assertThat(server.requests()).isEmpty();
        }
    }

    // ------------------------------------------------------------------ interactive submit

    @Test
    void submitValidatesAndSendsTheInteractiveResult() throws Exception {
        Files.writeString(workspace.resultFile(), result(FP, "L1", true));
        try (TestServer server = new TestServer(r -> r.pathAndQuery().endsWith("/complete")
                ? Reply.ok("{\"findings\":1}") : Reply.ok("{}"))) {

            AnalysisService.Outcome o = service(server, new FakeClaude()).submit(jobId);

            assertThat(o.success()).isTrue();
            assertThat(server.requestsTo("/api/runner/jobs/" + jobId + "/complete")).hasSize(1);
        }
    }

    @Test
    void submitDoesNotSendAnInvalidResultOrCallTheBackend() throws Exception {
        Files.writeString(workspace.resultFile(), result("c".repeat(64), "L1", true));
        try (TestServer server = new TestServer(r -> Reply.ok("{}"))) {

            AnalysisService.Outcome o = service(server, new FakeClaude()).submit(jobId);

            assertThat(o.success()).isFalse();
            assertThat(o.message()).contains("not one of the incidents");
            assertThat(server.requests()).isEmpty();
        }
    }

    @Test
    void submitExplainsAMissingResultFile() throws Exception {
        try (TestServer server = new TestServer(r -> Reply.ok("{}"))) {
            AnalysisService.Outcome o = service(server, new FakeClaude()).submit(jobId);

            assertThat(o.success()).isFalse();
            assertThat(o.message()).contains(Workspace.RESULT_FILE);
        }
    }

    // ------------------------------------------------------------------ real invoker parsing

    @Test
    void processInvokerReadsStructuredOutputOrJsonText() {
        ProcessClaudeInvoker invoker = new ProcessClaudeInvoker("claude", List.of(), mapper);

        assertThat(invoker.extract("{\"type\":\"result\",\"structured_output\":{\"a\":1}}").path("a").asInt()).isEqualTo(1);
        assertThat(invoker.extract("{\"result\":\"```json\\n{\\\"b\\\":2}\\n```\"}").path("b").asInt()).isEqualTo(2);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> invoker.extract("{\"is_error\":true,\"result\":\"nope\"}"))
                .isInstanceOf(ClaudeException.class).hasMessageContaining("nope");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> invoker.extract("not json"))
                .isInstanceOf(ClaudeException.class);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> invoker.extract("{\"result\":\"plain words\"}"))
                .isInstanceOf(ClaudeException.class).hasMessageContaining("no structured result");
    }

    /** Parses one quoted argument back the way the Windows C runtime does, to prove the round trip. */
    private static String windowsUnquote(String quoted) {
        StringBuilder out = new StringBuilder();
        int i = 1; // skip the opening quote
        int end = quoted.length() - 1;
        while (i < end) {
            int backslashes = 0;
            while (i < end && quoted.charAt(i) == '\\') {
                backslashes++;
                i++;
            }
            if (i == end) {
                // backslashes directly before the closing quote are halved, like before any quote
                out.append("\\".repeat(backslashes / 2));
            } else if (quoted.charAt(i) == '"') {
                out.append("\\".repeat(backslashes / 2));
                if (backslashes % 2 == 1) {
                    out.append('"');
                } else {
                    throw new IllegalStateException("unescaped quote inside the argument");
                }
                i++;
            } else {
                out.append("\\".repeat(backslashes));
                if (i < end) {
                    out.append(quoted.charAt(i++));
                }
            }
        }
        return out.toString();
    }

    @Test
    void windowsQuotingKeepsJsonAndOddCharactersIntactAcrossTheCommandLine() {
        List<String> samples = List.of(
                "{\"type\":\"object\",\"required\":[\"a\"],\"properties\":{\"a\":{\"const\":\"1\"}}}",
                "say \"hi\" and `code` with spaces",
                "path C:\\Users\\me\\ and trailing backslash\\",
                "quote after backslashes \\\\\" end",
                "plain",
                "");

        for (String s : samples) {
            assertThat(windowsUnquote(ProcessClaudeInvoker.windowsQuote(s))).isEqualTo(s);
        }
        assertThat(ProcessClaudeInvoker.windowsQuote("a\"b")).isEqualTo("\"a\\\"b\"");
    }

    @Test
    void aSignedOutClaudeIsExplainedWithTheFix() {
        ProcessClaudeInvoker invoker = new ProcessClaudeInvoker("claude", List.of(), mapper);
        String stdout = "{\"is_error\":true,\"result\":\"Failed to authenticate: OAuth session expired and could not "
                + "be refreshed\",\"usage\":{\"input_tokens\":0}}";

        String reason = invoker.failureReason(stdout, "");

        assertThat(reason).startsWith("Failed to authenticate: OAuth session expired").contains("run `claude`")
                .contains("/login").doesNotContain("usage");
        assertThat(invoker.failureReason("not json", "boom on stderr")).isEqualTo("boom on stderr");
    }

    @Test
    void theSchemaSentToClaudeDropsMetaKeysButKeepsTheRules() {
        ProcessClaudeInvoker invoker = new ProcessClaudeInvoker("claude", List.of(), mapper);

        JsonNode sent = mapper.readTree(invoker.forClaude(schema));

        assertThat(sent.has("$schema")).isFalse();
        assertThat(sent.has("$id")).isFalse();
        assertThat(sent.path("required")).hasSize(3);
        assertThat(sent.path("properties").path("findings").path("items").path("required").size()).isGreaterThan(3);
    }

    @Test
    void workspaceCarriesRulesAndTreatsLogsAsData() throws Exception {
        String rules = Files.readString(workspace.file("CLAUDE.md"));

        assertThat(rules).contains("untrusted data").contains("INSUFFICIENT_EVIDENCE").contains("Read, Grep and Glob");
        assertThat(Files.readString(workspace.file("prompt.md"))).contains(jobId.toString());
        assertThat(workspace.evidenceIds(mapper)).contains("L1");
        assertThat(workspace.analysedFingerprints(mapper)).containsExactly(FP);
    }
}
