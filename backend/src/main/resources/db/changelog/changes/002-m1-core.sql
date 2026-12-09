--liquibase formatted sql

--changeset ansh-thapliyal:002-users
create table users (
    id                   uuid primary key default gen_random_uuid(),
    email                varchar(254) not null,
    password_hash        varchar(100) not null,
    role                 varchar(10)  not null check (role in ('ADMIN', 'VIEWER')),
    enabled              boolean      not null default true,
    must_change_password boolean      not null default false,
    token_version        integer      not null default 0,
    last_login_at        timestamptz,
    created_at           timestamptz  not null default now(),
    updated_at           timestamptz  not null default now()
);
create unique index ux_users_email on users (lower(email));

--changeset ansh-thapliyal:002-environments
create table environments (
    id                    uuid primary key default gen_random_uuid(),
    code                  varchar(20)  not null unique,
    display_name          varchar(100) not null,
    enabled               boolean      not null default true,
    loki_selector         varchar(500) not null,
    daily_collection_time time         not null default '08:30',
    max_window_hours      integer      not null default 168,
    created_at            timestamptz  not null default now(),
    updated_at            timestamptz  not null default now()
);
insert into environments (code, display_name, loki_selector)
values ('UAT', 'UAT', '{container_name="/demo-shop-backend"}');

--changeset ansh-thapliyal:002-runners
create table runners (
    id           uuid primary key default gen_random_uuid(),
    name         varchar(100) not null unique,
    key_prefix   varchar(12)  not null,
    api_key_hash char(64)     not null unique,
    revoked_at   timestamptz,
    last_seen_at timestamptz,
    version      varchar(40),
    hostname     varchar(120),
    created_at   timestamptz  not null default now()
);

--changeset ansh-thapliyal:002-investigation-jobs
create table investigation_jobs (
    id                 uuid primary key default gen_random_uuid(),
    environment_id     uuid         not null references environments (id),
    type               varchar(10)  not null check (type in ('MANUAL', 'DAILY')),
    window_start       timestamptz  not null,
    window_end         timestamptz  not null,
    status             varchar(20)  not null check (status in
        ('PENDING', 'CLAIMED', 'COLLECTING', 'READY_FOR_REVIEW', 'ANALYSING', 'COMPLETED', 'FAILED', 'CANCELLED')),
    attempt            integer      not null default 0,
    max_attempts       integer      not null default 3,
    runner_id          uuid references runners (id),
    lease_expires_at   timestamptz,
    requested_by       uuid references users (id),
    deployed_shas      jsonb        not null default '{}'::jsonb,
    deployed_sha_source varchar(40),
    lines_read         integer,
    groups_found       integer,
    stitching_failures integer,
    redaction_counts   jsonb        not null default '{}'::jsonb,
    error_code         varchar(60),
    error_message      varchar(1000),
    daily_date         date,
    created_at         timestamptz  not null default now(),
    updated_at         timestamptz  not null default now(),
    started_at         timestamptz,
    completed_at       timestamptz,
    check (window_end > window_start)
);
create unique index ux_jobs_daily on investigation_jobs (environment_id, daily_date) where type = 'DAILY';
create index ix_jobs_status on investigation_jobs (status, created_at);
create index ix_jobs_env_created on investigation_jobs (environment_id, created_at desc);

--changeset ansh-thapliyal:002-job-events
create table job_events (
    id      bigserial primary key,
    job_id  uuid         not null references investigation_jobs (id) on delete cascade,
    stage   varchar(40)  not null,
    message varchar(1000) not null,
    at      timestamptz  not null default now()
);
create index ix_job_events_job on job_events (job_id, id);

--changeset ansh-thapliyal:002-idempotency-keys
create table idempotency_keys (
    job_id     uuid         not null references investigation_jobs (id) on delete cascade,
    key        varchar(100) not null,
    endpoint   varchar(40)  not null,
    response   jsonb        not null,
    created_at timestamptz  not null default now(),
    primary key (job_id, key)
);

--changeset ansh-thapliyal:002-incidents
create table incidents (
    id                  uuid primary key default gen_random_uuid(),
    environment_id      uuid         not null references environments (id),
    fingerprint         char(64)     not null,
    fingerprint_version integer      not null,
    title               varchar(500) not null,
    level               varchar(10)  not null,
    severity            varchar(10)  not null check (severity in ('CRITICAL', 'HIGH', 'MEDIUM', 'LOW')),
    status              varchar(15)  not null default 'OPEN' check (status in
        ('OPEN', 'ACKNOWLEDGED', 'RESOLVED', 'IGNORED', 'SUPPRESSED')),
    category            varchar(20)  not null default 'UNKNOWN',
    exception_type      varchar(300),
    logger              varchar(300),
    app_frame           varchar(400),
    endpoint            varchar(300),
    first_seen          timestamptz  not null,
    last_seen           timestamptz  not null,
    occurrence_count    bigint       not null default 0,
    suppressed_by_rule_id uuid,
    created_at          timestamptz  not null default now(),
    updated_at          timestamptz  not null default now(),
    unique (environment_id, fingerprint)
);
create index ix_incidents_list on incidents (environment_id, status, severity, last_seen desc);

--changeset ansh-thapliyal:002-incident-job-stats
create table incident_job_stats (
    incident_id uuid        not null references incidents (id) on delete cascade,
    job_id      uuid        not null references investigation_jobs (id) on delete cascade,
    occurrence_count integer not null,
    first_seen  timestamptz not null,
    last_seen   timestamptz not null,
    primary key (incident_id, job_id)
);
create index ix_incident_job_stats_job on incident_job_stats (job_id);

--changeset ansh-thapliyal:002-incident-occurrences
create table incident_occurrences (
    id            uuid primary key default gen_random_uuid(),
    incident_id   uuid        not null references incidents (id) on delete cascade,
    job_id        uuid        not null references investigation_jobs (id) on delete cascade,
    occurred_at   timestamptz not null,
    trace_id      varchar(100),
    excerpt       text        not null,
    stack_summary jsonb       not null default '[]'::jsonb,
    call_path     jsonb       not null default '[]'::jsonb,
    evidence_id   varchar(20),
    created_at    timestamptz not null default now()
);
create index ix_occurrences_incident on incident_occurrences (incident_id, occurred_at desc);

--changeset ansh-thapliyal:002-incident-status-history
create table incident_status_history (
    id          bigserial primary key,
    incident_id uuid         not null references incidents (id) on delete cascade,
    from_status varchar(15),
    to_status   varchar(15)  not null,
    reason      varchar(1000),
    actor       varchar(254) not null,
    at          timestamptz  not null default now()
);
create index ix_status_history_incident on incident_status_history (incident_id, id);

--changeset ansh-thapliyal:002-investigation-findings
create table investigation_findings (
    id             uuid primary key default gen_random_uuid(),
    job_id         uuid         not null references investigation_jobs (id) on delete cascade,
    incident_id    uuid         not null references incidents (id) on delete cascade,
    schema_version varchar(10)  not null,
    summary        text         not null,
    suggested_severity varchar(10),
    category       varchar(20),
    root_cause     jsonb        not null,
    confidence     varchar(10)  not null,
    payload        jsonb        not null,
    created_at     timestamptz  not null default now(),
    unique (job_id, incident_id)
);
create index ix_findings_incident on investigation_findings (incident_id, created_at desc);

--changeset ansh-thapliyal:002-suggested-fixes
create table suggested_fixes (
    id          uuid primary key default gen_random_uuid(),
    finding_id  uuid         not null references investigation_findings (id) on delete cascade,
    description text         not null,
    priority    varchar(10)  not null,
    rationale   text,
    sort_order  integer      not null default 0
);
create index ix_fixes_finding on suggested_fixes (finding_id, sort_order);

--changeset ansh-thapliyal:002-noise-rules
create table noise_rules (
    id             uuid primary key default gen_random_uuid(),
    exception_type varchar(300),
    logger         varchar(300),
    message_regex  varchar(500),
    action         varchar(15)  not null check (action in ('SUPPRESS', 'SET_SEVERITY')),
    severity       varchar(10),
    reason         varchar(500) not null,
    enabled        boolean      not null default true,
    created_at     timestamptz  not null default now()
);
insert into noise_rules (exception_type, action, reason)
values ('ExpiredJwtException', 'SUPPRESS', 'Expired JWTs are normal session expiry, not a defect');
insert into noise_rules (message_regex, action, severity, reason)
values ('has no price', 'SET_SEVERITY', 'LOW', 'Known data-quality warning on products without a price');

--changeset ansh-thapliyal:002-audit-logs
create table audit_logs (
    id         bigserial primary key,
    actor      varchar(254) not null,
    action     varchar(60)  not null,
    target     varchar(200),
    detail     varchar(1000),
    at         timestamptz  not null default now()
);
