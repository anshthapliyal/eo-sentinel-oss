package com.eo.sentinel.runner;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Runner identities. The API key is shown once at creation; only its SHA-256 hash is stored.
 * Authentication results are cached in memory so idle polling never touches the database;
 * revoking a runner evicts it immediately.
 */
@Repository
public class RunnerStore {

    private static final Duration LAST_SEEN_WRITE_INTERVAL = Duration.ofMinutes(10);
    private static final SecureRandom RANDOM = new SecureRandom();

    public record RunnerView(UUID id, String name, String keyPrefix, Instant revokedAt, Instant lastSeenAt,
            String version, String hostname, Instant createdAt) {
    }

    public record CreatedRunner(RunnerView runner, String apiKey) {
    }

    private final JdbcClient jdbc;
    private final ConcurrentHashMap<String, RunnerPrincipal> byKeyHash = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, Instant> lastSeenWritten = new ConcurrentHashMap<>();

    public RunnerStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    static String sha256Hex(String s) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public CreatedRunner create(String name) {
        byte[] raw = new byte[32];
        RANDOM.nextBytes(raw);
        String key = "eor_" + Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
        UUID id = jdbc.sql("""
                insert into runners (name, key_prefix, api_key_hash) values (?, ?, ?) returning id
                """).params(name, key.substring(0, 12), sha256Hex(key)).query(UUID.class).single();
        return new CreatedRunner(get(id).orElseThrow(), key);
    }

    private static RunnerView map(java.sql.ResultSet rs, int i) throws java.sql.SQLException {
        return new RunnerView(rs.getObject("id", UUID.class), rs.getString("name"), rs.getString("key_prefix"),
                instant(rs, "revoked_at"), instant(rs, "last_seen_at"), rs.getString("version"),
                rs.getString("hostname"), instant(rs, "created_at"));
    }

    private static Instant instant(java.sql.ResultSet rs, String col) throws java.sql.SQLException {
        var ts = rs.getTimestamp(col);
        return ts == null ? null : ts.toInstant();
    }

    private static final String COLUMNS =
            "id, name, key_prefix, revoked_at, last_seen_at, version, hostname, created_at";

    public Optional<RunnerView> get(UUID id) {
        return jdbc.sql("select " + COLUMNS + " from runners where id = ?").param(id).query(RunnerStore::map)
                .optional();
    }

    public List<RunnerView> list() {
        return jdbc.sql("select " + COLUMNS + " from runners order by created_at").query(RunnerStore::map).list();
    }

    /** Returns the runner for a presented API key, or empty when unknown or revoked. */
    public Optional<RunnerPrincipal> authenticate(String apiKey) {
        String hash = sha256Hex(apiKey);
        RunnerPrincipal cached = byKeyHash.get(hash);
        if (cached != null) {
            return Optional.of(cached);
        }
        Optional<RunnerPrincipal> found = jdbc.sql(
                "select id, name from runners where api_key_hash = ? and revoked_at is null")
                .param(hash).query((rs, i) -> new RunnerPrincipal(rs.getObject("id", UUID.class),
                        rs.getString("name"))).optional();
        found.ifPresent(p -> byKeyHash.put(hash, p));
        return found;
    }

    public boolean revoke(UUID id) {
        int n = jdbc.sql("update runners set revoked_at = now() where id = ? and revoked_at is null")
                .param(id).update();
        byKeyHash.values().removeIf(p -> p.id().equals(id));
        return n > 0;
    }

    /** Called by the hello endpoint: records version and host, always written (rare). */
    public void hello(UUID id, String version, String hostname) {
        jdbc.sql("update runners set version = ?, hostname = ?, last_seen_at = now() where id = ?")
                .params(version, hostname, id).update();
        lastSeenWritten.put(id, Instant.now());
    }

    /** Throttled to one write per ten minutes so polling does not keep Neon awake. */
    public void touchLastSeen(UUID id) {
        Instant last = lastSeenWritten.get(id);
        Instant now = Instant.now();
        if (last != null && last.plus(LAST_SEEN_WRITE_INTERVAL).isAfter(now)) {
            return;
        }
        lastSeenWritten.put(id, now);
        jdbc.sql("update runners set last_seen_at = now() where id = ?").param(id).update();
    }
}
