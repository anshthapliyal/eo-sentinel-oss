package com.eo.sentinel;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.eo.sentinel.auth.UserStore;
import com.eo.sentinel.job.JobService;
import com.eo.sentinel.job.WorkSignal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** End to end through HTTP: login, runner key, job lifecycle, ingest, findings, leases, revocation. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
class M1FlowIntegrationTest {

    private static final String ADMIN_EMAIL = "admin@example.test";
    private static final String VIEWER_EMAIL = "viewer@example.test";
    private static final String PASSWORD = "test-password-123";

    @Autowired MockMvc mvc;
    @Autowired JsonMapper mapper;
    @Autowired UserStore users;
    @Autowired PasswordEncoder encoder;
    @Autowired JdbcClient jdbc;
    @Autowired JobService jobService;
    @Autowired WorkSignal signal;

    @BeforeEach
    void seedUsers() {
        users.create(ADMIN_EMAIL, encoder.encode(PASSWORD), "ADMIN", false);
        users.create(VIEWER_EMAIL, encoder.encode(PASSWORD), "VIEWER", false);
        signal.refresh();
    }

    // ------------------------------------------------------------------ helpers

    private JsonNode json(MvcResult r) throws Exception {
        return mapper.readTree(r.getResponse().getContentAsString());
    }

    private String login(String email) throws Exception {
        MvcResult r = mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"" + email + "\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isOk()).andReturn();
        return json(r).get("token").asString();
    }

    private MockHttpServletRequestBuilder as(String token, MockHttpServletRequestBuilder b) {
        return b.header("Authorization", "Bearer " + token);
    }

    private MockHttpServletRequestBuilder asRunner(String key, MockHttpServletRequestBuilder b) {
        return b.header("Authorization", "Runner " + key).contentType(MediaType.APPLICATION_JSON);
    }

    private String createRunner(String adminToken, String name) throws Exception {
        MvcResult r = mvc.perform(as(adminToken, post("/api/runners")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"" + name + "\"}")).andExpect(status().isCreated()).andReturn();
        return json(r).get("apiKey").asString();
    }

    private UUID createJob(String adminToken) throws Exception {
        Instant end = Instant.now().minus(1, ChronoUnit.HOURS);
        Instant start = end.minus(2, ChronoUnit.HOURS);
        MvcResult r = mvc.perform(as(adminToken, post("/api/jobs")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"environment\":\"UAT\",\"windowStart\":\"" + start + "\",\"windowEnd\":\"" + end + "\"}"))
                .andExpect(status().isCreated()).andReturn();
        return UUID.fromString(json(r).get("id").asString());
    }

    private String occurrencesBody() {
        Instant t = Instant.now().minus(90, ChronoUnit.MINUTES);
        return """
                {"linesRead": 1200, "stitchingFailures": 0,
                 "redactionCounts": {"EMAIL": 3},
                 "deployedShas": {"backend": "abc123"}, "deployedShaSource": "BRANCH_HEAD",
                 "groups": [
                  {"level": "ERROR", "exceptionType": "java.lang.NullPointerException",
                   "logger": "com.example.shop.service.OrderService",
                   "normalisedMessage": "Cannot invoke X because Y is null",
                   "message": "Cannot invoke X because order is null",
                   "appFrame": "OrderService.placeOrder", "endpoint": "POST /api/v1/orders",
                   "firstSeen": "%1$s", "lastSeen": "%1$s", "count": 7,
                   "occurrences": [{"at": "%1$s", "traceId": "t-1", "excerpt": "ERROR boom",
                     "stack": ["OrderService.placeOrder(OrderService.java:88)"], "callPath": ["OrderController.placeOrder"],
                     "evidenceId": "L1"}]},
                  {"level": "WARN", "logger": "com.example.shop.job.Sync",
                   "normalisedMessage": "Product <N> has no price",
                   "message": "Product 12 has no price", "firstSeen": "%1$s", "lastSeen": "%1$s",
                   "count": 40, "occurrences": []},
                  {"level": "ERROR", "exceptionType": "io.jsonwebtoken.ExpiredJwtException",
                   "logger": "com.example.shop.security.JwtFilter", "normalisedMessage": "JWT expired",
                   "message": "JWT expired", "firstSeen": "%1$s", "lastSeen": "%1$s", "count": 12,
                   "occurrences": []}
                 ]}
                """.formatted(t);
    }

    private JsonNode submitOccurrences(String key, UUID jobId, String idemKey) throws Exception {
        return json(mvc.perform(asRunner(key, post("/api/runner/jobs/" + jobId + "/occurrences"))
                .header("Idempotency-Key", idemKey).content(occurrencesBody())).andExpect(status().isOk())
                .andReturn());
    }

    // ------------------------------------------------------------------ tests

    @Test
    void loginMeAndRoleEnforcement() throws Exception {
        mvc.perform(get("/api/jobs")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"" + ADMIN_EMAIL + "\",\"password\":\"wrong\"}"))
                .andExpect(status().isUnauthorized());

        String admin = login(ADMIN_EMAIL);
        String viewer = login(VIEWER_EMAIL);
        mvc.perform(as(admin, get("/api/auth/me"))).andExpect(status().isOk());
        mvc.perform(as(viewer, get("/api/jobs"))).andExpect(status().isOk());
        mvc.perform(as(viewer, post("/api/runners")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"nope\"}")).andExpect(status().isForbidden());
        Instant end = Instant.now().minus(1, ChronoUnit.HOURS);
        mvc.perform(as(viewer, post("/api/jobs")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"environment\":\"UAT\",\"windowStart\":\"" + end.minus(1, ChronoUnit.HOURS)
                        + "\",\"windowEnd\":\"" + end + "\"}")).andExpect(status().isForbidden());
    }

    private String loginWith(String email, String password) throws Exception {
        MvcResult r = mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"" + email + "\",\"password\":\"" + password + "\"}"))
                .andExpect(status().isOk()).andReturn();
        return json(r).get("token").asString();
    }

    @Test
    void adminCreatesAReadOnlyGuestWhoCanOnlyRead() throws Exception {
        String admin = login(ADMIN_EMAIL);
        JsonNode created = json(mvc.perform(as(admin, post("/api/users")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"Guest@Example.test\",\"role\":\"VIEWER\",\"mustChangePassword\":false}"))
                .andExpect(status().isCreated()).andReturn());
        String password = created.get("password").asString();
        String guestId = created.get("user").get("id").asString();
        assertThat(password).hasSize(16);
        assertThat(created.get("user").get("email").asString()).isEqualTo("guest@example.test");
        assertThat(created.get("user").get("role").asString()).isEqualTo("VIEWER");
        assertThat(created.toString()).doesNotContain("passwordHash");

        // The guest signs in straight away (no forced change) and can read, but not change anything.
        String guest = loginWith("guest@example.test", password);
        mvc.perform(as(guest, get("/api/jobs"))).andExpect(status().isOk());
        mvc.perform(as(guest, get("/api/incidents"))).andExpect(status().isOk());
        mvc.perform(as(guest, get("/api/users"))).andExpect(status().isForbidden());
        mvc.perform(as(guest, post("/api/users")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"x@example.test\",\"role\":\"ADMIN\"}")).andExpect(status().isForbidden());
        UUID jobId = createJob(admin);
        mvc.perform(as(guest, post("/api/jobs/" + jobId + "/cancel"))).andExpect(status().isForbidden());

        // Same email again, any case: refused.
        mvc.perform(as(admin, post("/api/users")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"GUEST@example.test\",\"role\":\"VIEWER\"}")).andExpect(status().isConflict());

        // A reset gives a new password; the old one and the guest's open session stop working.
        String fresh = json(mvc.perform(as(admin, post("/api/users/" + guestId + "/reset-password"))
                .contentType(MediaType.APPLICATION_JSON).content("{\"mustChangePassword\":false}"))
                .andExpect(status().isOk()).andReturn()).get("password").asString();
        assertThat(fresh).isNotEqualTo(password);
        mvc.perform(as(guest, get("/api/jobs"))).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"guest@example.test\",\"password\":\"" + password + "\"}"))
                .andExpect(status().isUnauthorized());
        guest = loginWith("guest@example.test", fresh);

        // Disabled: signed out at once and cannot sign in; enabled again: can.
        mvc.perform(as(admin, post("/api/users/" + guestId + "/disable"))).andExpect(status().isOk());
        mvc.perform(as(guest, get("/api/jobs"))).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"guest@example.test\",\"password\":\"" + fresh + "\"}"))
                .andExpect(status().isUnauthorized());
        mvc.perform(as(admin, post("/api/users/" + guestId + "/enable"))).andExpect(status().isOk());
        loginWith("guest@example.test", fresh);

        JsonNode list = json(mvc.perform(as(admin, get("/api/users"))).andExpect(status().isOk()).andReturn());
        assertThat(list.toString()).contains("guest@example.test").doesNotContain("passwordHash");
    }

    @Test
    void newUsersMustChangeTheirPasswordByDefaultAndAdminsCannotLockThemselvesOut() throws Exception {
        String admin = login(ADMIN_EMAIL);
        JsonNode created = json(mvc.perform(as(admin, post("/api/users")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"person@example.test\",\"role\":\"VIEWER\"}"))
                .andExpect(status().isCreated()).andReturn());
        assertThat(created.get("user").get("mustChangePassword").asBoolean()).isTrue();
        mvc.perform(as(admin, post("/api/users")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"not-an-email\",\"role\":\"OWNER\"}")).andExpect(status().isBadRequest());

        String adminId = json(mvc.perform(as(admin, get("/api/auth/me"))).andReturn()).get("id").asString();
        mvc.perform(as(admin, post("/api/users/" + adminId + "/disable"))).andExpect(status().isBadRequest());
        mvc.perform(as(admin, post("/api/users/" + adminId + "/reset-password"))).andExpect(status().isBadRequest());
    }

    @Test
    void logoutRevokesTheToken() throws Exception {
        String admin = login(ADMIN_EMAIL);
        mvc.perform(as(admin, post("/api/auth/logout"))).andExpect(status().isOk());
        mvc.perform(as(admin, get("/api/auth/me"))).andExpect(status().isUnauthorized());
    }

    @Test
    void mustChangePasswordBlocksOtherEndpoints() throws Exception {
        users.create("new@example.test", encoder.encode(PASSWORD), "ADMIN", true);
        String token = login("new@example.test");
        mvc.perform(as(token, get("/api/jobs"))).andExpect(status().isForbidden());
        mvc.perform(as(token, post("/api/auth/change-password")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"currentPassword\":\"" + PASSWORD + "\",\"newPassword\":\"a-much-longer-password\"}"))
                .andExpect(status().isOk());
    }

    @Test
    void aWrongCurrentPasswordIsAFormErrorNotAnEndedSession() throws Exception {
        String token = login(ADMIN_EMAIL);

        MvcResult wrong = mvc.perform(as(token, post("/api/auth/change-password")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"currentPassword\":\"not-my-password\",\"newPassword\":\"a-much-longer-password\"}"))
                .andExpect(status().isBadRequest()).andReturn();

        assertThat(json(wrong).get("code").asString()).isEqualTo("CURRENT_PASSWORD_INCORRECT");
        // the session is still valid and the old password still works
        mvc.perform(as(token, get("/api/auth/me"))).andExpect(status().isOk());
        login(ADMIN_EMAIL);
    }

    @Test
    void windowValidation() throws Exception {
        String admin = login(ADMIN_EMAIL);
        Instant now = Instant.now();
        mvc.perform(as(admin, post("/api/jobs")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"environment\":\"UAT\",\"windowStart\":\"" + now.minus(400, ChronoUnit.HOURS)
                        + "\",\"windowEnd\":\"" + now.minus(1, ChronoUnit.HOURS) + "\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(as(admin, post("/api/jobs")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"environment\":\"NOPE\",\"windowStart\":\"" + now.minus(2, ChronoUnit.HOURS)
                        + "\",\"windowEnd\":\"" + now.minus(1, ChronoUnit.HOURS) + "\"}"))
                .andExpect(status().isNotFound());
    }

    @Test
    void fullInvestigationLifecycle() throws Exception {
        String admin = login(ADMIN_EMAIL);
        String key = createRunner(admin, "laptop-test");
        UUID jobId = createJob(admin);

        // claim -> collecting
        MvcResult next = mvc.perform(asRunner(key, get("/api/runner/jobs/next"))).andExpect(status().isOk())
                .andReturn();
        assertThat(json(next).get("id").asString()).isEqualTo(jobId.toString());
        assertThat(json(next).get("status").asString()).isEqualTo("CLAIMED");
        assertThat(json(next).get("lokiSelector").asString()).contains("demo-shop-backend");
        mvc.perform(asRunner(key, post("/api/runner/jobs/" + jobId + "/heartbeat"))
                .content("{\"stage\":\"COLLECTING\",\"message\":\"Reading Loki\"}")).andExpect(status().isOk());

        // ingest requires an idempotency key
        mvc.perform(asRunner(key, post("/api/runner/jobs/" + jobId + "/occurrences")).content(occurrencesBody()))
                .andExpect(status().isBadRequest());
        JsonNode first = submitOccurrences(key, jobId, "occ-1");
        assertThat(first.get("jobStatus").asString()).isEqualTo("READY_FOR_REVIEW");
        assertThat(first.get("activeIncidents").asInt()).isEqualTo(2);
        // a retry returns the stored answer and does not double count
        JsonNode retry = submitOccurrences(key, jobId, "occ-1");
        assertThat(retry).isEqualTo(first);
        Long counted = jdbc.sql("select sum(occurrence_count) from incidents").query(Long.class).single();
        assertThat(counted).isEqualTo(59L);

        // dashboard: suppressed noise hidden, HIGH before LOW
        JsonNode list = json(mvc.perform(as(admin, get("/api/incidents?jobId=" + jobId)))
                .andExpect(status().isOk()).andReturn());
        assertThat(list.get("total").asInt()).isEqualTo(2);
        assertThat(list.get("items").get(0).get("severity").asString()).isEqualTo("HIGH");
        assertThat(list.get("items").get(1).get("severity").asString()).isEqualTo("LOW");
        assertThat(list.get("items").get(0).get("jobOccurrenceCount").asInt()).isEqualTo(7);
        String fingerprint = list.get("items").get(0).get("fingerprint").asString();
        String incidentId = list.get("items").get(0).get("id").asString();
        assertThat(json(mvc.perform(as(admin, get("/api/incidents?status=SUPPRESSED&jobId=" + jobId)))
                .andReturn()).get("total").asInt()).isEqualTo(1);

        JsonNode job = json(mvc.perform(as(admin, get("/api/jobs/" + jobId))).andReturn());
        assertThat(job.get("job").get("status").asString()).isEqualTo("READY_FOR_REVIEW");
        assertThat(job.get("job").get("deployedShas").get("backend").asString()).isEqualTo("abc123");
        assertThat(job.get("job").get("deployedShaSource").asString()).isEqualTo("BRANCH_HEAD");

        // analysis: invalid result is rejected with every problem listed
        mvc.perform(asRunner(key, post("/api/runner/jobs/" + jobId + "/analysis/start"))).andExpect(status().isOk());
        String bad = """
                {"schemaVersion": "1", "jobId": "%s", "findings": [
                  {"fingerprint": "%s", "severity": "HIGH", "category": "BACKEND", "summary": "s",
                   "rootCause": {"description": "d", "confidence": "MEDIUM"}, "requiresHumanReview": true},
                  {"fingerprint": "%s", "severity": "WRONG", "category": "BACKEND", "summary": "s",
                   "rootCause": {"description": "d", "confidence": "MEDIUM"}, "requiresHumanReview": false}]}
                """.formatted(jobId, fingerprint, "f".repeat(64));
        MvcResult rejected = mvc.perform(asRunner(key, post("/api/runner/jobs/" + jobId + "/complete"))
                .header("Idempotency-Key", "done-bad").content(bad)).andExpect(status().isUnprocessableContent())
                .andReturn();
        assertThat(json(rejected).get("errors").toString()).contains("does not belong to this job")
                .contains("severity").contains("requiresHumanReview");

        String good = """
                {"schemaVersion": "1", "jobId": "%s", "notes": "n", "findings": [
                  {"fingerprint": "%s", "incidentTitle": "NPE", "severity": "HIGH", "category": "BACKEND",
                   "summary": "Order is null on checkout",
                   "rootCause": {"description": "No null check", "confidence": "INSUFFICIENT_EVIDENCE",
                     "evidence": [{"id": "L1"}, {"id": "S1", "line": 88}]},
                   "recommendations": [{"description": "Guard against null", "priority": "HIGH", "rationale": "r"}],
                   "testCases": ["checkout with unknown order"], "requiresHumanReview": true}]}
                """.formatted(jobId, fingerprint);
        JsonNode done = json(mvc.perform(asRunner(key, post("/api/runner/jobs/" + jobId + "/complete"))
                .header("Idempotency-Key", "done-1").content(good)).andExpect(status().isOk()).andReturn());
        assertThat(done.get("findings").asInt()).isEqualTo(1);
        JsonNode doneAgain = json(mvc.perform(asRunner(key, post("/api/runner/jobs/" + jobId + "/complete"))
                .header("Idempotency-Key", "done-1").content(good)).andExpect(status().isOk()).andReturn());
        assertThat(doneAgain).isEqualTo(done);

        JsonNode detail = json(mvc.perform(as(admin, get("/api/incidents/" + incidentId)))
                .andExpect(status().isOk()).andReturn());
        assertThat(detail.get("findings").size()).isEqualTo(1);
        assertThat(detail.get("findings").get(0).get("fixes").get(0).get("description").asString())
                .isEqualTo("Guard against null");
        assertThat(detail.get("incident").get("category").asString()).isEqualTo("BACKEND");
        assertThat(detail.get("occurrences").size()).isEqualTo(1);
        assertThat(json(mvc.perform(as(admin, get("/api/jobs/" + jobId))).andReturn()).get("job").get("status")
                .asString()).isEqualTo("COMPLETED");

        // status workflow: ignoring needs a reason and is recorded
        mvc.perform(as(admin, patch("/api/incidents/" + incidentId + "/status"))
                .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"IGNORED\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(as(admin, patch("/api/incidents/" + incidentId + "/status"))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"status\":\"IGNORED\",\"reason\":\"Known and accepted\"}")).andExpect(status().isOk());
        JsonNode after = json(mvc.perform(as(admin, get("/api/incidents/" + incidentId))).andReturn());
        assertThat(after.get("incident").get("status").asString()).isEqualTo("IGNORED");
        assertThat(after.get("history").get(0).get("reason").asString()).isEqualTo("Known and accepted");
    }

    @Test
    void recurringResolvedIncidentReopens() throws Exception {
        String admin = login(ADMIN_EMAIL);
        String key = createRunner(admin, "laptop-reopen");
        UUID job1 = createJob(admin);
        mvc.perform(asRunner(key, get("/api/runner/jobs/next"))).andExpect(status().isOk());
        JsonNode first = submitOccurrences(key, job1, "k1");
        String incidentId = first.get("incidents").get(0).get("incidentId").asString();
        mvc.perform(as(admin, patch("/api/incidents/" + incidentId + "/status"))
                .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"RESOLVED\"}"))
                .andExpect(status().isOk());

        UUID job2 = createJob(admin);
        mvc.perform(asRunner(key, get("/api/runner/jobs/next"))).andExpect(status().isOk());
        submitOccurrences(key, job2, "k2");
        JsonNode detail = json(mvc.perform(as(admin, get("/api/incidents/" + incidentId))).andReturn());
        assertThat(detail.get("incident").get("status").asString()).isEqualTo("OPEN");
        assertThat(detail.get("incident").get("occurrenceCount").asInt()).isEqualTo(14);
    }

    @Test
    void leaseExpiryRetriesThenFails() throws Exception {
        String admin = login(ADMIN_EMAIL);
        String key = createRunner(admin, "laptop-lease");
        UUID jobId = createJob(admin);

        for (int attempt = 1; attempt <= 3; attempt++) {
            mvc.perform(asRunner(key, get("/api/runner/jobs/next"))).andExpect(status().isOk());
            jdbc.sql("update investigation_jobs set lease_expires_at = now() - interval '1 minute' where id = ?")
                    .param(jobId).update();
            jobService.sweepExpired();
            String expected = attempt < 3 ? "PENDING" : "FAILED";
            assertThat(jdbc.sql("select status from investigation_jobs where id = ?").param(jobId)
                    .query(String.class).single()).isEqualTo(expected);
            signal.refresh();
        }
        assertThat(jdbc.sql("select error_code from investigation_jobs where id = ?").param(jobId)
                .query(String.class).single()).isEqualTo("LEASE_EXPIRED");
    }

    @Test
    void runnerFailureReleasesJobForRetry() throws Exception {
        String admin = login(ADMIN_EMAIL);
        String key = createRunner(admin, "laptop-fail");
        UUID jobId = createJob(admin);
        mvc.perform(asRunner(key, get("/api/runner/jobs/next"))).andExpect(status().isOk());
        mvc.perform(asRunner(key, post("/api/runner/jobs/" + jobId + "/fail")).content(
                "{\"code\":\"GRAFANA_UNREACHABLE\",\"message\":\"VPN down\"}")).andExpect(status().isBadRequest());
        JsonNode failed = json(mvc.perform(asRunner(key, post("/api/runner/jobs/" + jobId + "/fail"))
                .header("Idempotency-Key", "f1")
                .content("{\"code\":\"GRAFANA_UNREACHABLE\",\"message\":\"VPN down\"}"))
                .andExpect(status().isOk()).andReturn());
        assertThat(failed.get("status").asString()).isEqualTo("PENDING");
        assertThat(failed.get("errorCode").asString()).isEqualTo("GRAFANA_UNREACHABLE");
    }

    @Test
    void runnerKeysAreRequiredAndRevocableAtOnce() throws Exception {
        String admin = login(ADMIN_EMAIL);
        mvc.perform(get("/api/runner/jobs/next")).andExpect(status().isUnauthorized());
        mvc.perform(asRunner("eor_notarealkeyatall", get("/api/runner/jobs/next")))
                .andExpect(status().isUnauthorized());
        // a dashboard JWT is not a runner key
        mvc.perform(as(admin, get("/api/runner/jobs/next"))).andExpect(status().isUnauthorized());

        MvcResult created = mvc.perform(as(admin, post("/api/runners")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"laptop-revoke\"}")).andExpect(status().isCreated()).andReturn();
        String key = json(created).get("apiKey").asString();
        String runnerId = json(created).get("runner").get("id").asString();
        assertThat(key).startsWith("eor_");
        assertThat(created.getResponse().getContentAsString()).doesNotContain("apiKeyHash");
        mvc.perform(asRunner(key, get("/api/runner/jobs/next"))).andExpect(status().isNoContent());
        mvc.perform(as(admin, post("/api/runners/" + runnerId + "/revoke"))).andExpect(status().isOk());
        mvc.perform(asRunner(key, get("/api/runner/jobs/next"))).andExpect(status().isUnauthorized());
    }

    @Test
    void dailyJobIsCreatedOncePerDayAndContinuesFromTheLastWindow() throws Exception {
        String admin = login(ADMIN_EMAIL);
        String key = createRunner(admin, "laptop-daily");

        // First ever daily job: the last 24 hours.
        MvcResult first = mvc.perform(asRunner(key, post("/api/runner/jobs/daily")).content("{\"environment\":\"UAT\"}"))
                .andExpect(status().isCreated()).andReturn();
        JsonNode job = json(first).get("job");
        UUID id = UUID.fromString(job.get("id").asString());
        assertThat(json(first).get("created").asBoolean()).isTrue();
        assertThat(job.get("type").asString()).isEqualTo("DAILY");
        assertThat(job.get("status").asString()).isEqualTo("PENDING");
        Instant start = Instant.parse(job.get("windowStart").asString());
        Instant end = Instant.parse(job.get("windowEnd").asString());
        assertThat(java.time.Duration.between(start, end)).isEqualTo(java.time.Duration.ofHours(24));

        // Same day again: the same job, not a second one.
        JsonNode again = json(mvc.perform(asRunner(key, post("/api/runner/jobs/daily")).content("{}"))
                .andExpect(status().isOk()).andReturn());
        assertThat(again.get("created").asBoolean()).isFalse();
        assertThat(again.get("job").get("id").asString()).isEqualTo(id.toString());
        mvc.perform(asRunner(key, get("/api/runner/jobs/next"))).andExpect(status().isOk());

        // Next day: the window starts where yesterday's ended.
        Instant yesterdayEnd = Instant.now().minus(26, ChronoUnit.HOURS).truncatedTo(ChronoUnit.SECONDS);
        jdbc.sql("""
                update investigation_jobs set daily_date = daily_date - 1, window_start = ?, window_end = ? where id = ?
                """).params(java.sql.Timestamp.from(yesterdayEnd.minus(24, ChronoUnit.HOURS)),
                java.sql.Timestamp.from(yesterdayEnd), id).update();
        JsonNode next = json(mvc.perform(asRunner(key, post("/api/runner/jobs/daily")).content("{}"))
                .andExpect(status().isCreated()).andReturn()).get("job");
        assertThat(Instant.parse(next.get("windowStart").asString())).isEqualTo(yesterdayEnd);

        // A dashboard user cannot start one.
        mvc.perform(as(admin, post("/api/runner/jobs/daily"))).andExpect(status().isUnauthorized());
    }

    @Test
    void runnerCannotTouchAnotherRunnersJob() throws Exception {
        String admin = login(ADMIN_EMAIL);
        String keyA = createRunner(admin, "runner-a");
        String keyB = createRunner(admin, "runner-b");
        UUID jobId = createJob(admin);
        mvc.perform(asRunner(keyA, get("/api/runner/jobs/next"))).andExpect(status().isOk());
        mvc.perform(asRunner(keyB, post("/api/runner/jobs/" + jobId + "/heartbeat")).content("{}"))
                .andExpect(status().isConflict());
    }
}
