package com.eo.sentinel.auth;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * User persistence plus a 60-second cache of each user's token version, so a request carrying a JWT
 * does not need a database round trip every time. Bumping the version evicts the entry at once.
 */
@Repository
public class UserStore {

    private static final Duration CACHE_TTL = Duration.ofSeconds(60);
    private static final String COLUMNS =
            "id, email, password_hash, role, enabled, must_change_password, token_version";

    private record Cached(UserAccount user, Instant at) {
    }

    private final JdbcClient jdbc;
    private final ConcurrentHashMap<UUID, Cached> cache = new ConcurrentHashMap<>();

    public UserStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    private static UserAccount map(java.sql.ResultSet rs, int i) throws java.sql.SQLException {
        return new UserAccount(rs.getObject("id", UUID.class), rs.getString("email"), rs.getString("password_hash"),
                rs.getString("role"), rs.getBoolean("enabled"), rs.getBoolean("must_change_password"),
                rs.getInt("token_version"));
    }

    public Optional<UserAccount> findByEmail(String email) {
        return jdbc.sql("select " + COLUMNS + " from users where lower(email) = lower(?)")
                .param(email).query(UserStore::map).optional();
    }

    public Optional<UserAccount> findById(UUID id) {
        return jdbc.sql("select " + COLUMNS + " from users where id = ?").param(id).query(UserStore::map).optional();
    }

    /** Cached lookup used on every authenticated request. */
    public Optional<UserAccount> findByIdCached(UUID id) {
        Cached c = cache.get(id);
        if (c != null && c.at().plus(CACHE_TTL).isAfter(Instant.now())) {
            return Optional.of(c.user());
        }
        Optional<UserAccount> fresh = findById(id);
        fresh.ifPresentOrElse(u -> cache.put(id, new Cached(u, Instant.now())), () -> cache.remove(id));
        return fresh;
    }

    public long count() {
        return jdbc.sql("select count(*) from users").query(Long.class).single();
    }

    public UserAccount create(String email, String passwordHash, String role, boolean mustChangePassword) {
        UUID id = jdbc.sql("""
                insert into users (email, password_hash, role, must_change_password)
                values (?, ?, ?, ?) returning id
                """).params(email.trim().toLowerCase(), passwordHash, role, mustChangePassword)
                .query(UUID.class).single();
        return findById(id).orElseThrow();
    }

    /** Adds a viewer unless the address already has an account; two first sign-ins at once are harmless. */
    public boolean createViewerIfAbsent(String email, String passwordHash) {
        return jdbc.sql("""
                insert into users (email, password_hash, role) values (?, ?, 'VIEWER') on conflict do nothing
                """).params(email, passwordHash).update() > 0;
    }

    public List<UserAccount> list() {
        return jdbc.sql("select " + COLUMNS + " from users order by email").query(UserStore::map).list();
    }

    /** What the Users page shows: never the password hash. */
    public record UserSummary(UUID id, String email, String role, boolean enabled, boolean mustChangePassword,
            Instant lastLoginAt, Instant createdAt) {
    }

    public List<UserSummary> summaries() {
        return jdbc.sql("""
                select id, email, role, enabled, must_change_password, last_login_at, created_at
                from users order by role, email
                """).query((rs, i) -> new UserSummary(rs.getObject("id", UUID.class), rs.getString("email"),
                        rs.getString("role"), rs.getBoolean("enabled"), rs.getBoolean("must_change_password"),
                        com.eo.sentinel.common.Db.instant(rs, "last_login_at"),
                        com.eo.sentinel.common.Db.instant(rs, "created_at"))).list();
    }

    public Optional<UserSummary> summary(UUID id) {
        return summaries().stream().filter(u -> u.id().equals(id)).findFirst();
    }

    /** Enabling or disabling also revokes the user's current tokens. */
    public boolean setEnabled(UUID id, boolean enabled) {
        int n = jdbc.sql("""
                update users set enabled = ?, token_version = token_version + 1, updated_at = now() where id = ?
                """).params(enabled, id).update();
        cache.remove(id);
        return n > 0;
    }

    /** Sets a password chosen by an administrator, and signs the user out everywhere. */
    public boolean resetPassword(UUID id, String passwordHash, boolean mustChangePassword) {
        int n = jdbc.sql("""
                update users set password_hash = ?, must_change_password = ?,
                    token_version = token_version + 1, updated_at = now() where id = ?
                """).params(passwordHash, mustChangePassword, id).update();
        cache.remove(id);
        return n > 0;
    }

    public void touchLogin(UUID id) {
        jdbc.sql("update users set last_login_at = now() where id = ?").param(id).update();
    }

    /** Revokes every token issued so far for this user. */
    public void bumpTokenVersion(UUID id) {
        jdbc.sql("update users set token_version = token_version + 1, updated_at = now() where id = ?")
                .param(id).update();
        cache.remove(id);
    }

    public void updatePassword(UUID id, String passwordHash) {
        jdbc.sql("""
                update users set password_hash = ?, must_change_password = false,
                    token_version = token_version + 1, updated_at = now() where id = ?
                """).params(passwordHash, id).update();
        cache.remove(id);
    }
}
