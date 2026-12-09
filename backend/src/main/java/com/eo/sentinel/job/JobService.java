package com.eo.sentinel.job;

import com.eo.sentinel.common.ApiException;
import com.eo.sentinel.common.AuditLog;
import com.eo.sentinel.common.Db;
import com.eo.sentinel.common.Json;
import com.eo.sentinel.job.JobModels.JobAssignment;
import com.eo.sentinel.job.JobModels.JobDetail;
import com.eo.sentinel.job.JobModels.JobEvent;
import com.eo.sentinel.job.JobModels.JobView;
import com.eo.sentinel.job.JobModels.LockedJob;
import com.eo.sentinel.runner.RunnerPrincipal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Job lifecycle: PENDING, CLAIMED, COLLECTING, READY_FOR_REVIEW, ANALYSING and the
 * terminal states, with five-minute leases that the runner renews by heartbeat.
 */
@Service
public class JobService {

    static final int LEASE_MINUTES = 5;
    private static final Set<String> TERMINAL = Set.of("COMPLETED", "FAILED", "CANCELLED");

    /** Daily jobs are counted per calendar day in the team's time zone. */
    public static final ZoneId DAILY_ZONE = ZoneId.of("Asia/Kolkata");
    static final Duration DAILY_FIRST_WINDOW = Duration.ofHours(24);
    static final Duration DAILY_MAX_CATCH_UP = Duration.ofDays(3);

    /** {@code created} is false when today's daily job already existed. */
    public record DailyJob(JobView job, boolean created) {
    }

    private static final String SELECT = """
            select j.*, e.code as env_code, r.name as runner_name
            from investigation_jobs j
            join environments e on e.id = j.environment_id
            left join runners r on r.id = j.runner_id
            """;

    private final JdbcClient jdbc;
    private final Json json;
    private final WorkSignal signal;
    private final AuditLog audit;

    public JobService(JdbcClient jdbc, Json json, WorkSignal signal, AuditLog audit) {
        this.jdbc = jdbc;
        this.json = json;
        this.signal = signal;
        this.audit = audit;
    }

    private JobView mapView(java.sql.ResultSet rs, int i) throws java.sql.SQLException {
        return new JobView(Db.uuid(rs, "id"), rs.getString("env_code"), rs.getString("type"),
                Db.instant(rs, "window_start"), Db.instant(rs, "window_end"), rs.getString("status"),
                rs.getInt("attempt"), rs.getInt("max_attempts"), Db.uuid(rs, "runner_id"),
                rs.getString("runner_name"), json.read(rs.getString("deployed_shas")),
                rs.getString("deployed_sha_source"), Db.integer(rs, "lines_read"), Db.integer(rs, "groups_found"),
                Db.integer(rs, "stitching_failures"), json.read(rs.getString("redaction_counts")),
                rs.getString("error_code"), rs.getString("error_message"), Db.instant(rs, "created_at"),
                Db.instant(rs, "started_at"), Db.instant(rs, "completed_at"));
    }

    // ---------------------------------------------------------------- dashboard side

    private record Env(UUID id, int maxWindowHours) {
    }

    private Env enabledEnvironment(String envCode) {
        var env = jdbc.sql("select id, enabled, max_window_hours from environments where code = ?")
                .param(envCode).query((rs, i) -> new Object[] {Db.uuid(rs, "id"), rs.getBoolean("enabled"),
                        rs.getInt("max_window_hours")}).optional()
                .orElseThrow(() -> ApiException.notFound("Environment " + envCode));
        if (!(Boolean) env[1]) {
            throw ApiException.badRequest("ENVIRONMENT_DISABLED", "Environment " + envCode + " is disabled");
        }
        return new Env((UUID) env[0], (Integer) env[2]);
    }

    @Transactional
    public JobView createManual(String envCode, Instant start, Instant end, UUID userId, String actor) {
        Env env = enabledEnvironment(envCode);
        if (!end.isAfter(start)) {
            throw ApiException.badRequest("BAD_WINDOW", "The window end must be after its start");
        }
        if (end.isAfter(Instant.now().plus(Duration.ofMinutes(5)))) {
            throw ApiException.badRequest("BAD_WINDOW", "The window cannot end in the future");
        }
        int maxHours = env.maxWindowHours();
        if (Duration.between(start, end).toHours() > maxHours) {
            throw ApiException.badRequest("WINDOW_TOO_LARGE", "The window cannot exceed " + maxHours + " hours");
        }
        UUID id = jdbc.sql("""
                insert into investigation_jobs (environment_id, type, window_start, window_end, status, requested_by)
                values (?, 'MANUAL', ?, ?, 'PENDING', ?) returning id
                """).params(env.id(), Db.ts(start), Db.ts(end), userId).query(UUID.class).single();
        event(id, "CREATED", "Investigation requested by " + actor);
        signal.pendingAdded();
        audit.record(actor, "JOB_CREATED", id.toString(), envCode + " " + start + " to " + end);
        return get(id);
    }

    /**
     * Today's daily investigation for the environment, created on first call and returned as is afterwards
     * (one per environment per calendar day in {@link #DAILY_ZONE}, enforced by a unique index). The window
     * runs from where the last daily job that was not failed or cancelled ended, so consecutive days neither
     * overlap nor leave gaps; after days without a run it reaches back at most {@link #DAILY_MAX_CATCH_UP}.
     * The first ever daily job covers the last {@link #DAILY_FIRST_WINDOW}.
     */
    @Transactional
    public DailyJob createDaily(String envCode, RunnerPrincipal runner) {
        Env env = enabledEnvironment(envCode);
        LocalDate today = LocalDate.now(DAILY_ZONE);
        Optional<UUID> existing = todaysDaily(env.id(), today);
        if (existing.isPresent()) {
            return new DailyJob(get(existing.get()), false);
        }
        Instant end = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        Duration reach = DAILY_MAX_CATCH_UP.compareTo(Duration.ofHours(env.maxWindowHours())) < 0
                ? DAILY_MAX_CATCH_UP : Duration.ofHours(env.maxWindowHours());
        Instant earliest = end.minus(reach);
        Instant start = jdbc.sql("""
                select max(window_end) as last_end from investigation_jobs
                where environment_id = ? and type = 'DAILY' and status not in ('FAILED', 'CANCELLED')
                """).param(env.id()).query((rs, i) -> Db.instant(rs, "last_end")).list().stream()
                .filter(java.util.Objects::nonNull).findFirst()
                .map(previous -> previous.isBefore(earliest) ? earliest : previous)
                .orElse(end.minus(DAILY_FIRST_WINDOW));
        if (!end.isAfter(start)) {
            start = end.minus(DAILY_FIRST_WINDOW);
        }
        Optional<UUID> inserted = jdbc.sql("""
                insert into investigation_jobs (environment_id, type, window_start, window_end, status, daily_date)
                values (?, 'DAILY', ?, ?, 'PENDING', ?)
                on conflict (environment_id, daily_date) where type = 'DAILY' do nothing
                returning id
                """).params(env.id(), Db.ts(start), Db.ts(end), today).query(UUID.class).optional();
        if (inserted.isEmpty()) {
            // Another call created it between our check and the insert.
            return new DailyJob(get(todaysDaily(env.id(), today).orElseThrow()), false);
        }
        UUID id = inserted.get();
        event(id, "CREATED", "Daily investigation started by runner " + runner.name());
        signal.pendingAdded();
        audit.record("runner:" + runner.name(), "JOB_CREATED", id.toString(),
                envCode + " daily " + start + " to " + end);
        return new DailyJob(get(id), true);
    }

    private Optional<UUID> todaysDaily(UUID envId, LocalDate day) {
        return jdbc.sql("""
                select id from investigation_jobs where environment_id = ? and type = 'DAILY' and daily_date = ?
                """).params(envId, day).query(UUID.class).optional();
    }

    public JobView get(UUID id) {
        sweepExpired();
        return jdbc.sql(SELECT + " where j.id = ?").param(id).query(this::mapView).optional()
                .orElseThrow(() -> ApiException.notFound("Job"));
    }

    public JobDetail detail(UUID id) {
        JobView job = get(id);
        List<JobEvent> events = jdbc.sql("select id, stage, message, at from job_events where job_id = ? order by id")
                .param(id).query((rs, i) -> new JobEvent(rs.getLong("id"), rs.getString("stage"),
                        rs.getString("message"), Db.instant(rs, "at"))).list();
        return new JobDetail(job, events);
    }

    public List<JobView> list(String envCode, int limit) {
        sweepExpired();
        int capped = Math.max(1, Math.min(limit, 100));
        if (envCode == null || envCode.isBlank()) {
            return jdbc.sql(SELECT + " order by j.created_at desc limit ?").param(capped).query(this::mapView).list();
        }
        return jdbc.sql(SELECT + " where e.code = ? order by j.created_at desc limit ?")
                .params(envCode, capped).query(this::mapView).list();
    }

    @Transactional
    public JobView cancel(UUID id, String actor) {
        int n = jdbc.sql("""
                update investigation_jobs set status = 'CANCELLED', completed_at = now(), updated_at = now(),
                    runner_id = null, lease_expires_at = null
                where id = ? and status in ('PENDING', 'READY_FOR_REVIEW')
                """).param(id).update();
        if (n == 0) {
            get(id);
            throw ApiException.conflict("INVALID_STATE", "Only pending or ready-for-review jobs can be cancelled");
        }
        signal.refresh();
        event(id, "CANCELLED", "Cancelled by " + actor);
        audit.record(actor, "JOB_CANCELLED", id.toString(), null);
        return get(id);
    }

    // ---------------------------------------------------------------- runner side

    @Transactional
    public Optional<JobAssignment> claim(RunnerPrincipal runner) {
        sweepExpired();
        Optional<UUID> claimed = jdbc.sql("""
                update investigation_jobs set status = 'CLAIMED', runner_id = ?,
                    lease_expires_at = now() + interval '5 minutes', attempt = attempt + 1,
                    started_at = coalesce(started_at, now()), error_code = null, error_message = null,
                    updated_at = now()
                where id = (select id from investigation_jobs where status = 'PENDING'
                            order by created_at limit 1 for update skip locked)
                returning id
                """).param(runner.id()).query(UUID.class).optional();
        if (claimed.isEmpty()) {
            signal.refresh();
            return Optional.empty();
        }
        signal.pendingRemoved();
        signal.leasedAdded();
        UUID id = claimed.get();
        JobAssignment a = assignment(id);
        event(id, "CLAIMED", "Claimed by runner " + runner.name() + " (attempt " + a.attempt() + ")");
        return Optional.of(a);
    }

    public JobAssignment assignment(UUID id) {
        return jdbc.sql("""
                select j.id, e.code, e.loki_selector, j.type, j.window_start, j.window_end, j.status, j.attempt
                from investigation_jobs j join environments e on e.id = j.environment_id where j.id = ?
                """).param(id).query((rs, i) -> new JobAssignment(Db.uuid(rs, "id"), rs.getString("code"),
                        rs.getString("loki_selector"), rs.getString("type"), Db.instant(rs, "window_start"),
                        Db.instant(rs, "window_end"), rs.getString("status"), rs.getInt("attempt")))
                .optional().orElseThrow(() -> ApiException.notFound("Job"));
    }

    public List<JobAssignment> listByStatus(String status) {
        sweepExpired();
        return jdbc.sql("select id from investigation_jobs where status = ? order by created_at")
                .param(status).query(UUID.class).list().stream().map(this::assignment).toList();
    }

    /**
     * Locks the job row and checks that the runner owns it and the state allows the operation.
     * READY_FOR_REVIEW jobs have no owner, so ownership is only checked for leased states.
     */
    public LockedJob lockOwned(UUID id, RunnerPrincipal runner, String... allowed) {
        LockedJob j = jdbc.sql("""
                select j.id, j.environment_id, e.code, j.status, j.runner_id, j.attempt, j.max_attempts
                from investigation_jobs j join environments e on e.id = j.environment_id
                where j.id = ? for update of j
                """).param(id).query((rs, i) -> new LockedJob(Db.uuid(rs, "id"), Db.uuid(rs, "environment_id"),
                        rs.getString("code"), rs.getString("status"), Db.uuid(rs, "runner_id"),
                        rs.getInt("attempt"), rs.getInt("max_attempts"))).optional()
                .orElseThrow(() -> ApiException.notFound("Job"));
        if (!Arrays.asList(allowed).contains(j.status())) {
            throw ApiException.conflict("INVALID_STATE",
                    "The job is " + j.status() + ", which does not allow this operation");
        }
        if (j.runnerId() != null && !j.runnerId().equals(runner.id())) {
            throw ApiException.conflict("NOT_JOB_OWNER", "The job is held by another runner");
        }
        return j;
    }

    @Transactional
    public JobView heartbeat(UUID id, RunnerPrincipal runner, String stage, String message) {
        LockedJob j = lockOwned(id, runner, "CLAIMED", "COLLECTING", "ANALYSING");
        String newStatus = "CLAIMED".equals(j.status()) && "COLLECTING".equals(stage) ? "COLLECTING" : j.status();
        jdbc.sql("""
                update investigation_jobs set status = ?, lease_expires_at = now() + interval '5 minutes',
                    updated_at = now() where id = ?
                """).params(newStatus, id).update();
        if (message != null && !message.isBlank()) {
            event(id, stage == null ? newStatus : stage, message);
        }
        return get(id);
    }

    @Transactional
    public JobView startAnalysis(UUID id, RunnerPrincipal runner) {
        LockedJob j = lockOwned(id, runner, "READY_FOR_REVIEW", "ANALYSING");
        if ("READY_FOR_REVIEW".equals(j.status())) {
            jdbc.sql("""
                    update investigation_jobs set status = 'ANALYSING', runner_id = ?,
                        lease_expires_at = now() + interval '5 minutes', updated_at = now() where id = ?
                    """).params(runner.id(), id).update();
            signal.leasedAdded();
            event(id, "ANALYSING", "Analysis started by runner " + runner.name());
        }
        return get(id);
    }

    /** Releases the job after a runner-reported failure: retry, fall back to review, or fail for good. */
    @Transactional
    public JobView fail(UUID id, RunnerPrincipal runner, String code, String message) {
        LockedJob j = lockOwned(id, runner, "CLAIMED", "COLLECTING", "ANALYSING");
        String next;
        if ("ANALYSING".equals(j.status())) {
            next = "READY_FOR_REVIEW";
        } else if (j.attempt() < j.maxAttempts()) {
            next = "PENDING";
        } else {
            next = "FAILED";
        }
        jdbc.sql("""
                update investigation_jobs set status = ?, runner_id = null, lease_expires_at = null,
                    error_code = ?, error_message = ?, updated_at = now(),
                    completed_at = case when ? = 'FAILED' then now() else completed_at end
                where id = ?
                """).params(next, truncate(code, 60), truncate(message, 1000), next, id).update();
        signal.leasedRemoved();
        if ("PENDING".equals(next)) {
            signal.pendingAdded();
        }
        event(id, "FAILED_ATTEMPT", "Runner reported " + code + ": " + truncate(message, 500)
                + (TERMINAL.contains(next) ? "" : " (will be retried or reviewed)"));
        return get(id);
    }

    /** Marks a leased job finished. Used by the occurrences and complete steps. */
    void finish(UUID id, String status) {
        jdbc.sql("""
                update investigation_jobs set status = ?, runner_id = case when ? = 'READY_FOR_REVIEW' then null
                    else runner_id end, lease_expires_at = null, updated_at = now(),
                    completed_at = case when ? = 'COMPLETED' then now() else completed_at end where id = ?
                """).params(status, status, status, id).update();
        signal.leasedRemoved();
    }

    void event(UUID jobId, String stage, String message) {
        jdbc.sql("insert into job_events (job_id, stage, message) values (?, ?, ?)")
                .params(jobId, truncate(stage, 40), truncate(message, 1000)).update();
    }

    // ---------------------------------------------------------------- lease sweep

    /** Reclaims jobs whose runner stopped heartbeating. Correctness never depends on the scheduler. */
    @Transactional
    public int sweepExpired() {
        int retried = jdbc.sql("""
                update investigation_jobs set status = 'PENDING', runner_id = null, lease_expires_at = null,
                    error_code = 'LEASE_EXPIRED', error_message = 'The runner stopped responding', updated_at = now()
                where status in ('CLAIMED', 'COLLECTING') and lease_expires_at < now() and attempt < max_attempts
                """).update();
        int failed = jdbc.sql("""
                update investigation_jobs set status = 'FAILED', runner_id = null, lease_expires_at = null,
                    error_code = 'LEASE_EXPIRED', error_message = 'The runner stopped responding',
                    completed_at = now(), updated_at = now()
                where status in ('CLAIMED', 'COLLECTING') and lease_expires_at < now()
                """).update();
        int review = jdbc.sql("""
                update investigation_jobs set status = 'READY_FOR_REVIEW', runner_id = null, lease_expires_at = null,
                    error_code = 'ANALYSIS_LEASE_EXPIRED', error_message = 'The analysis stopped responding',
                    updated_at = now()
                where status = 'ANALYSING' and lease_expires_at < now()
                """).update();
        int total = retried + failed + review;
        if (total > 0) {
            signal.refresh();
        }
        return total;
    }

    /** Runs only while some job holds a lease, so an idle service never wakes the database. */
    @Scheduled(fixedDelay = 60_000, initialDelay = 60_000)
    void scheduledSweep() {
        if (signal.hasLeased()) {
            sweepExpired();
        }
    }

    static String truncate(String s, int max) {
        if (s == null) {
            return null;
        }
        return s.length() <= max ? s : s.substring(0, max);
    }
}
