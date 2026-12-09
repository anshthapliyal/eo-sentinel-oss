package com.eo.sentinel.auth;

import com.eo.sentinel.common.Db;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** One-time reset tokens. The raw token only ever exists in the email link; the database keeps its hash. */
@Repository
public class PasswordResetTokenStore {

    private static final SecureRandom RANDOM = new SecureRandom();

    private final JdbcClient jdbc;

    public PasswordResetTokenStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    static String hash(String token) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Creates a fresh token for the user, invalidating any earlier unused ones, and returns the raw token. */
    public String issue(UUID userId, Instant expiresAt, String requestedIp) {
        invalidateUnused(userId);
        byte[] raw = new byte[32];
        RANDOM.nextBytes(raw);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
        jdbc.sql("""
                insert into password_reset_tokens (user_id, token_hash, expires_at, requested_ip)
                values (?, ?, ?, ?)
                """).params(userId, hash(token), Db.ts(expiresAt), requestedIp).update();
        return token;
    }

    /**
     * Marks the token used and returns its user, atomically, so a link works exactly once. Empty when the
     * token is unknown, already used or expired.
     */
    public Optional<UUID> consume(String token) {
        return jdbc.sql("""
                update password_reset_tokens set used_at = now()
                where token_hash = ? and used_at is null and expires_at > now()
                returning user_id
                """).param(hash(token)).query(UUID.class).optional();
    }

    public void invalidateUnused(UUID userId) {
        jdbc.sql("update password_reset_tokens set used_at = now() where user_id = ? and used_at is null")
                .param(userId).update();
    }
}
