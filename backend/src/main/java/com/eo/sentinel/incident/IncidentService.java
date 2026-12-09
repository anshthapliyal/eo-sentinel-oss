package com.eo.sentinel.incident;

import com.eo.sentinel.common.ApiException;
import com.eo.sentinel.common.AuditLog;
import com.eo.sentinel.common.Db;
import com.eo.sentinel.common.Json;
import com.eo.sentinel.incident.IncidentModels.FindingView;
import com.eo.sentinel.incident.IncidentModels.FixView;
import com.eo.sentinel.incident.IncidentModels.HistoryEntry;
import com.eo.sentinel.incident.IncidentModels.IncidentDetail;
import com.eo.sentinel.incident.IncidentModels.IncidentRef;
import com.eo.sentinel.incident.IncidentModels.IncidentSummary;
import com.eo.sentinel.incident.IncidentModels.JobStat;
import com.eo.sentinel.incident.IncidentModels.OccurrenceView;
import com.eo.sentinel.incident.IncidentModels.OccurrencesResponse;
import com.eo.sentinel.incident.IncidentModels.Page;
import com.eo.sentinel.incident.OccurrencesRequest.Group;
import com.eo.sentinel.incident.OccurrencesRequest.Occurrence;
import com.eo.sentinel.job.JobModels.LockedJob;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class IncidentService {

    private static final Set<String> SETTABLE_STATUSES = Set.of("OPEN", "ACKNOWLEDGED", "RESOLVED", "IGNORED");
    private static final Set<String> INACTIVE = Set.of("SUPPRESSED", "IGNORED");

    private record Rule(UUID id, String exceptionType, String logger, Pattern messageRegex, String action,
            String severity) {

        boolean matches(Group g) {
            if (exceptionType != null && !(g.exceptionType() != null && (g.exceptionType().equals(exceptionType)
                    || g.exceptionType().endsWith("." + exceptionType)))) {
                return false;
            }
            if (logger != null && !logger.equals(g.logger())) {
                return false;
            }
            if (messageRegex != null) {
                String m = g.message() != null ? g.message() : g.normalisedMessage();
                return m != null && messageRegex.matcher(m).find();
            }
            return exceptionType != null || logger != null;
        }
    }

    private final JdbcClient jdbc;
    private final Json json;
    private final AuditLog audit;

    public IncidentService(JdbcClient jdbc, Json json, AuditLog audit) {
        this.jdbc = jdbc;
        this.json = json;
        this.audit = audit;
    }

    // ---------------------------------------------------------------- ingest (runner)

    /**
     * Upserts incidents from a job's grouped evidence. The caller (RunnerJobService) has already locked
     * the job and moves it to its next state from the returned count of active incidents.
     */
    @Transactional
    public OccurrencesResponse ingest(LockedJob job, OccurrencesRequest req) {
        List<Rule> rules = loadRules();
        List<IncidentRef> refs = new ArrayList<>();
        int active = 0;
        for (Group g : req.groups()) {
            IncidentRef ref = upsertGroup(job, g, rules);
            refs.add(ref);
            if (!INACTIVE.contains(ref.status())) {
                active++;
            }
        }
        jdbc.sql("""
                update investigation_jobs set lines_read = ?, groups_found = ?, stitching_failures = ?,
                    redaction_counts = ?::jsonb, deployed_shas = ?::jsonb, deployed_sha_source = ?, updated_at = now()
                where id = ?
                """).params(req.linesRead(), refs.size(), req.stitchingFailures(),
                json.write(req.redactionCounts() == null ? java.util.Map.of() : req.redactionCounts()),
                json.write(req.deployedShas() == null ? java.util.Map.of() : req.deployedShas()),
                req.deployedShaSource(), job.id()).update();
        return new OccurrencesResponse(active > 0 ? "READY_FOR_REVIEW" : "COMPLETED", active, refs);
    }

    private IncidentRef upsertGroup(LockedJob job, Group g, List<Rule> rules) {
        String fp = Fingerprint.compute(job.environment(), g.level(), g.exceptionType(), g.logger(),
                g.normalisedMessage(), g.appFrame());
        Rule rule = rules.stream().filter(r -> r.matches(g)).findFirst().orElse(null);
        Optional<Object[]> existing = jdbc.sql(
                "select id, status, severity from incidents where environment_id = ? and fingerprint = ? for update")
                .params(job.environmentId(), fp)
                .query((rs, i) -> new Object[] {Db.uuid(rs, "id"), rs.getString("status"), rs.getString("severity")})
                .optional();
        UUID incidentId;
        String status;
        String severity;
        boolean isNew = existing.isEmpty();
        if (isNew) {
            severity = baseSeverity(g);
            status = "OPEN";
            UUID ruleId = null;
            if (rule != null) {
                if ("SUPPRESS".equals(rule.action())) {
                    status = "SUPPRESSED";
                    ruleId = rule.id();
                } else if (rule.severity() != null) {
                    severity = rule.severity();
                }
            }
            incidentId = jdbc.sql("""
                    insert into incidents (environment_id, fingerprint, fingerprint_version, title, level, severity,
                        status, exception_type, logger, app_frame, endpoint, first_seen, last_seen,
                        occurrence_count, suppressed_by_rule_id)
                    values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) returning id
                    """).params(job.environmentId(), fp, Fingerprint.VERSION, title(g), g.level().toUpperCase(),
                    severity, status, g.exceptionType(), g.logger(), g.appFrame(), g.endpoint(),
                    Db.ts(g.firstSeen()), Db.ts(g.lastSeen()), (long) g.count(), ruleId)
                    .query(UUID.class).single();
            history(incidentId, null, status, "First seen in job " + job.id(), "system");
        } else {
            incidentId = (UUID) existing.get()[0];
            status = (String) existing.get()[1];
            severity = (String) existing.get()[2];
            jdbc.sql("""
                    update incidents set first_seen = least(first_seen, ?), last_seen = greatest(last_seen, ?),
                        occurrence_count = occurrence_count + ?, updated_at = now() where id = ?
                    """).params(Db.ts(g.firstSeen()), Db.ts(g.lastSeen()), (long) g.count(), incidentId).update();
            if ("RESOLVED".equals(status)) {
                jdbc.sql("update incidents set status = 'OPEN', updated_at = now() where id = ?")
                        .param(incidentId).update();
                history(incidentId, "RESOLVED", "OPEN", "Recurred in job " + job.id(), "system");
                status = "OPEN";
            }
        }
        jdbc.sql("""
                insert into incident_job_stats (incident_id, job_id, occurrence_count, first_seen, last_seen)
                values (?, ?, ?, ?, ?)
                on conflict (incident_id, job_id) do update set
                    occurrence_count = incident_job_stats.occurrence_count + excluded.occurrence_count,
                    first_seen = least(incident_job_stats.first_seen, excluded.first_seen),
                    last_seen = greatest(incident_job_stats.last_seen, excluded.last_seen)
                """).params(incidentId, job.id(), g.count(), Db.ts(g.firstSeen()), Db.ts(g.lastSeen())).update();
        if (g.occurrences() != null) {
            for (Occurrence o : g.occurrences()) {
                jdbc.sql("""
                        insert into incident_occurrences (incident_id, job_id, occurred_at, trace_id, excerpt,
                            stack_summary, call_path, evidence_id)
                        values (?, ?, ?, ?, ?, ?::jsonb, ?::jsonb, ?)
                        """).params(incidentId, job.id(), Db.ts(o.at()), o.traceId(), o.excerpt(),
                        json.write(o.stack() == null ? List.of() : o.stack()),
                        json.write(o.callPath() == null ? List.of() : o.callPath()), o.evidenceId()).update();
            }
        }
        return new IncidentRef(incidentId, fp, status, severity, isNew);
    }

    static String baseSeverity(Group g) {
        boolean hasException = g.exceptionType() != null && !g.exceptionType().isBlank();
        return switch (g.level().toUpperCase()) {
            case "ERROR", "FATAL" -> hasException ? "HIGH" : "MEDIUM";
            case "WARN" -> "MEDIUM";
            default -> "LOW";
        };
    }

    static String title(Group g) {
        String msg = g.message() != null && !g.message().isBlank() ? g.message() : g.normalisedMessage();
        msg = msg.length() > 200 ? msg.substring(0, 200) + "..." : msg;
        String head = g.exceptionType() != null && !g.exceptionType().isBlank() ? simple(g.exceptionType())
                : simple(g.logger() == null ? "log" : g.logger());
        return head + ": " + msg;
    }

    private static String simple(String qualified) {
        int dot = qualified.lastIndexOf('.');
        return dot < 0 ? qualified : qualified.substring(dot + 1);
    }

    private List<Rule> loadRules() {
        return jdbc.sql("""
                select id, exception_type, logger, message_regex, action, severity
                from noise_rules where enabled order by created_at
                """).query((rs, i) -> {
            Pattern p = null;
            String regex = rs.getString("message_regex");
            if (regex != null) {
                try {
                    p = Pattern.compile(regex);
                } catch (PatternSyntaxException e) {
                    return null;
                }
            }
            return new Rule(Db.uuid(rs, "id"), rs.getString("exception_type"), rs.getString("logger"), p,
                    rs.getString("action"), rs.getString("severity"));
        }).list().stream().filter(r -> r != null).toList();
    }

    private void history(UUID incidentId, String from, String to, String reason, String actor) {
        jdbc.sql("""
                insert into incident_status_history (incident_id, from_status, to_status, reason, actor)
                values (?, ?, ?, ?, ?)
                """).params(incidentId, from, to, reason, actor).update();
    }

    // ---------------------------------------------------------------- dashboard queries

    private static final String SUMMARY_SELECT = """
            select i.id, e.code as env_code, i.fingerprint, i.title, i.level, i.severity, i.status, i.category,
                   i.exception_type, i.logger, i.app_frame, i.endpoint, i.first_seen, i.last_seen,
                   i.occurrence_count%s
            from incidents i join environments e on e.id = i.environment_id%s
            """;

    private IncidentSummary mapSummary(java.sql.ResultSet rs, int n, boolean withJobCount)
            throws java.sql.SQLException {
        return new IncidentSummary(Db.uuid(rs, "id"), rs.getString("env_code"), rs.getString("fingerprint").trim(),
                rs.getString("title"), rs.getString("level"), rs.getString("severity"), rs.getString("status"),
                rs.getString("category"), rs.getString("exception_type"), rs.getString("logger"),
                rs.getString("app_frame"), rs.getString("endpoint"), Db.instant(rs, "first_seen"),
                Db.instant(rs, "last_seen"), rs.getLong("occurrence_count"),
                withJobCount ? Db.integer(rs, "job_count") : null);
    }

    public Page<IncidentSummary> list(String environment, String status, String severity, UUID jobId, String q,
            int page, int size) {
        int pageSize = Math.max(1, Math.min(size, 100));
        int pageNo = Math.max(0, page);
        StringBuilder where = new StringBuilder(" where 1=1");
        List<Object> params = new ArrayList<>();
        String joinJob = "";
        String jobCol = "";
        if (jobId != null) {
            joinJob = " join incident_job_stats s on s.incident_id = i.id and s.job_id = ?";
            jobCol = ", s.occurrence_count as job_count";
        }
        List<Object> joinParams = new ArrayList<>();
        if (jobId != null) {
            joinParams.add(jobId);
        }
        if (environment != null && !environment.isBlank()) {
            where.append(" and e.code = ?");
            params.add(environment);
        }
        if (status != null && !status.isBlank()) {
            where.append(" and i.status = ?");
            params.add(status);
        } else {
            where.append(" and i.status <> 'SUPPRESSED'");
        }
        if (severity != null && !severity.isBlank()) {
            where.append(" and i.severity = ?");
            params.add(severity);
        }
        if (q != null && !q.isBlank()) {
            where.append(" and (i.title ilike ? or i.exception_type ilike ? or i.endpoint ilike ?)");
            String like = "%" + q.trim().replace("%", "\\%").replace("_", "\\_") + "%";
            params.add(like);
            params.add(like);
            params.add(like);
        }
        String from = String.format(SUMMARY_SELECT, jobCol, joinJob);
        boolean withJob = jobId != null;
        List<Object> all = new ArrayList<>(joinParams);
        all.addAll(params);
        long total = jdbc.sql("select count(*) from incidents i join environments e on e.id = i.environment_id"
                + joinJob + where).params(all.toArray()).query(Long.class).single();
        all.add(pageSize);
        all.add((long) pageNo * pageSize);
        List<IncidentSummary> items = jdbc.sql(from + where + """
                 order by array_position(array['CRITICAL','HIGH','MEDIUM','LOW']::text[], i.severity::text),
                          i.last_seen desc limit ? offset ?
                """).params(all.toArray()).query((rs, n) -> mapSummary(rs, n, withJob)).list();
        return new Page<>(items, total, pageNo, pageSize);
    }

    public IncidentDetail detail(UUID id) {
        IncidentSummary summary = jdbc.sql(String.format(SUMMARY_SELECT, "", "") + " where i.id = ?").param(id)
                .query((rs, n) -> mapSummary(rs, n, false)).optional()
                .orElseThrow(() -> ApiException.notFound("Incident"));
        List<OccurrenceView> occurrences = jdbc.sql("""
                select id, job_id, occurred_at, trace_id, excerpt, stack_summary::text as stack,
                       call_path::text as call_path, evidence_id
                from incident_occurrences where incident_id = ? order by occurred_at desc limit 20
                """).param(id).query((rs, n) -> new OccurrenceView(Db.uuid(rs, "id"), Db.uuid(rs, "job_id"),
                Db.instant(rs, "occurred_at"), rs.getString("trace_id"), rs.getString("excerpt"),
                json.read(rs.getString("stack")), json.read(rs.getString("call_path")),
                rs.getString("evidence_id"))).list();
        List<HistoryEntry> history = jdbc.sql("""
                select id, from_status, to_status, reason, actor, at from incident_status_history
                where incident_id = ? order by id desc
                """).param(id).query((rs, n) -> new HistoryEntry(rs.getLong("id"), rs.getString("from_status"),
                rs.getString("to_status"), rs.getString("reason"), rs.getString("actor"), Db.instant(rs, "at")))
                .list();
        List<FindingView> findings = jdbc.sql("""
                select id, job_id, summary, suggested_severity, category, confidence, root_cause::text as root_cause,
                       payload::text as payload, created_at
                from investigation_findings where incident_id = ? order by created_at desc
                """).param(id).query((rs, n) -> new FindingView(Db.uuid(rs, "id"), Db.uuid(rs, "job_id"),
                rs.getString("summary"), rs.getString("suggested_severity"), rs.getString("category"),
                rs.getString("confidence"), json.read(rs.getString("root_cause")), json.read(rs.getString("payload")),
                Db.instant(rs, "created_at"), fixes(Db.uuid(rs, "id")))).list();
        List<JobStat> jobs = jdbc.sql("""
                select job_id, occurrence_count, first_seen, last_seen from incident_job_stats
                where incident_id = ? order by last_seen desc
                """).param(id).query((rs, n) -> new JobStat(Db.uuid(rs, "job_id"), rs.getInt("occurrence_count"),
                Db.instant(rs, "first_seen"), Db.instant(rs, "last_seen"))).list();
        return new IncidentDetail(summary, occurrences, history, findings, jobs);
    }

    private List<FixView> fixes(UUID findingId) {
        return jdbc.sql("select description, priority, rationale from suggested_fixes where finding_id = ? "
                + "order by sort_order").param(findingId).query((rs, n) -> new FixView(rs.getString("description"),
                rs.getString("priority"), rs.getString("rationale"))).list();
    }

    @Transactional
    public IncidentSummary changeStatus(UUID id, String newStatus, String reason, String actor) {
        if (!SETTABLE_STATUSES.contains(newStatus)) {
            throw ApiException.badRequest("BAD_STATUS", "Status must be one of " + SETTABLE_STATUSES);
        }
        if ("IGNORED".equals(newStatus) && (reason == null || reason.isBlank())) {
            throw ApiException.badRequest("REASON_REQUIRED", "A reason is required to ignore an incident");
        }
        String current = jdbc.sql("select status from incidents where id = ? for update").param(id)
                .query(String.class).optional().orElseThrow(() -> ApiException.notFound("Incident"));
        if (!current.equals(newStatus)) {
            jdbc.sql("update incidents set status = ?, updated_at = now() where id = ?").params(newStatus, id)
                    .update();
            history(id, current, newStatus, reason == null ? null : reason.trim(), actor);
            audit.record(actor, "INCIDENT_STATUS", id.toString(), current + " to " + newStatus);
        }
        return detail(id).incident();
    }

    /** Used by the findings service to verify a finding refers to an incident seen in the job. */
    public Optional<UUID> incidentInJob(UUID jobId, String fingerprint) {
        return jdbc.sql("""
                select i.id from incidents i join incident_job_stats s on s.incident_id = i.id
                where s.job_id = ? and i.fingerprint = ?
                """).params(jobId, fingerprint).query(UUID.class).optional();
    }
}
