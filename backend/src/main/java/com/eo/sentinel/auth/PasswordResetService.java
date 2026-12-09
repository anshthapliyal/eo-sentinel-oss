package com.eo.sentinel.auth;

import com.eo.sentinel.common.ApiException;
import com.eo.sentinel.common.AuditLog;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.Executor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * "Forgot password" without giving anything away: asking for a reset always looks the same to the caller
 * whether or not the account exists, mail is sent in the background, and links are single-use,
 * short-lived and stored only as hashes.
 */
@Service
public class PasswordResetService {

    private static final Logger log = LoggerFactory.getLogger(PasswordResetService.class);

    private final UserStore users;
    private final PasswordResetTokenStore tokens;
    private final PasswordResetMailer mailer;
    private final Executor mailExecutor;
    private final PasswordEncoder encoder;
    private final AuditLog audit;
    private final String publicUrl;
    private final Duration tokenLifetime;

    /** Three requests per address and ten per client per hour is plenty for people and useless for abuse. */
    private final SlidingWindowLimiter perEmail = new SlidingWindowLimiter(3, Duration.ofHours(1));
    private final SlidingWindowLimiter perIp = new SlidingWindowLimiter(10, Duration.ofHours(1));

    public PasswordResetService(UserStore users, PasswordResetTokenStore tokens, PasswordResetMailer mailer,
            @Qualifier("mailExecutor") Executor mailExecutor, PasswordEncoder encoder, AuditLog audit,
            @Value("${eo.public-url:http://localhost:8080}") String publicUrl,
            @Value("${eo.reset.token-minutes:30}") long tokenMinutes) {
        this.users = users;
        this.tokens = tokens;
        this.mailer = mailer;
        this.mailExecutor = mailExecutor;
        this.encoder = encoder;
        this.audit = audit;
        this.publicUrl = publicUrl.replaceAll("/+$", "");
        this.tokenLifetime = Duration.ofMinutes(tokenMinutes);
    }

    /** Never reveals whether the address belongs to an account; the caller always gets the same answer. */
    public void requestReset(String email, String clientIp) {
        String normalised = email.trim().toLowerCase();
        if (!perIp.tryAcquire(clientIp) || !perEmail.tryAcquire(normalised)) {
            log.warn("Password reset rate limit reached for a client");
            return;
        }
        Optional<UserAccount> user = users.findByEmail(normalised).filter(UserAccount::enabled);
        if (user.isEmpty()) {
            return;
        }
        String token = tokens.issue(user.get().id(), Instant.now().plus(tokenLifetime), clientIp);
        String link = publicUrl + "/reset-password?token=" + URLEncoder.encode(token, StandardCharsets.UTF_8);
        audit.record(user.get().email(), "PASSWORD_RESET_REQUESTED", null, null);
        mailExecutor.execute(() -> {
            try {
                mailer.send(user.get().email(), link, tokenLifetime);
            } catch (RuntimeException e) {
                // Delivery problems are for the operator, not for whoever asked.
                log.error("Could not send the password reset email: {}", e.getMessage());
            }
        });
    }

    /** Sets the new password if the token is valid, then ends every existing session for the account. */
    @Transactional
    public void reset(String token, String newPassword) {
        UserAccount user = tokens.consume(token).flatMap(users::findById).filter(UserAccount::enabled)
                .orElseThrow(() -> ApiException.badRequest("INVALID_RESET_LINK",
                        "This reset link is invalid or has expired. Ask for a new one."));
        users.updatePassword(user.id(), encoder.encode(newPassword));
        tokens.invalidateUnused(user.id());
        audit.record(user.email(), "PASSWORD_RESET", null, null);
    }
}
