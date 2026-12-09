--liquibase formatted sql

--changeset ansh-thapliyal:003-password-reset-tokens
-- One-time password reset tokens. Only a SHA-256 hash of the token is stored, so a database read never
-- reveals a usable link.
create table password_reset_tokens (
    id           uuid primary key default gen_random_uuid(),
    user_id      uuid        not null references users (id) on delete cascade,
    token_hash   char(64)    not null unique,
    expires_at   timestamptz not null,
    used_at      timestamptz,
    requested_ip varchar(64),
    created_at   timestamptz not null default now()
);
create index ix_reset_tokens_user on password_reset_tokens (user_id) where used_at is null;
