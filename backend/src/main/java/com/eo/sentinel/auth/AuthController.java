package com.eo.sentinel.auth;

import com.eo.sentinel.common.ApiException;
import com.eo.sentinel.common.AuditLog;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/auth")
public class AuthController {

    public record LoginRequest(@NotBlank @Size(max = 254) String email, @NotBlank @Size(max = 200) String password) {
    }

    public record ChangePasswordRequest(@NotBlank String currentPassword,
            @NotBlank @Size(min = 12, max = 200) String newPassword) {
    }

    public record UserView(UUID id, String email, String role, boolean mustChangePassword) {
    }

    public record LoginResponse(String token, Instant expiresAt, UserView user) {
    }

    /** Verified against a user that does not exist, so a missing account costs the same time. */
    private final String dummyHash;

    private final UserStore users;
    private final PasswordEncoder encoder;
    private final JwtSupport jwt;
    private final LoginRateLimiter limiter;
    private final AuditLog audit;

    public AuthController(UserStore users, PasswordEncoder encoder, JwtSupport jwt, LoginRateLimiter limiter,
            AuditLog audit) {
        this.users = users;
        this.encoder = encoder;
        this.jwt = jwt;
        this.limiter = limiter;
        this.audit = audit;
        this.dummyHash = encoder.encode("not-a-real-password");
    }

    @PostMapping("/login")
    public LoginResponse login(@Valid @RequestBody LoginRequest req, HttpServletRequest http) {
        String ip = http.getRemoteAddr();
        if (limiter.isBlocked(ip, req.email())) {
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "TOO_MANY_ATTEMPTS",
                    "Too many failed sign-in attempts. Try again in a few minutes.");
        }
        UserAccount user = users.findByEmail(req.email()).orElse(null);
        boolean ok = encoder.matches(req.password(), user != null ? user.passwordHash() : dummyHash)
                && user != null && user.enabled();
        if (!ok) {
            limiter.recordFailure(ip, req.email());
            audit.record(req.email(), "LOGIN_FAILED", null, null);
            throw new ApiException(HttpStatus.UNAUTHORIZED, "BAD_CREDENTIALS", "Invalid email or password");
        }
        limiter.recordSuccess(req.email());
        users.touchLogin(user.id());
        audit.record(user.email(), "LOGIN", null, null);
        return respond(user);
    }

    @GetMapping("/me")
    public UserView me(Authentication auth) {
        UserAccount u = users.findById(userId(auth)).orElseThrow(() -> ApiException.notFound("User"));
        return view(u);
    }

    @PostMapping("/change-password")
    public LoginResponse changePassword(Authentication auth, @Valid @RequestBody ChangePasswordRequest req) {
        UserAccount u = users.findById(userId(auth)).orElseThrow(() -> ApiException.notFound("User"));
        if (!encoder.matches(req.currentPassword(), u.passwordHash())) {
            // 400, not 401: the session is fine, only this form field is wrong. A 401 would make the app treat it
            // as an expired session and sign the person out instead of showing the message.
            throw ApiException.badRequest("CURRENT_PASSWORD_INCORRECT", "Current password is incorrect");
        }
        if (encoder.matches(req.newPassword(), u.passwordHash())) {
            throw ApiException.badRequest("PASSWORD_UNCHANGED", "The new password must differ from the current one");
        }
        users.updatePassword(u.id(), encoder.encode(req.newPassword()));
        audit.record(u.email(), "PASSWORD_CHANGED", null, null);
        return respond(users.findById(u.id()).orElseThrow());
    }

    @PostMapping("/logout")
    public void logout(Authentication auth) {
        UUID id = userId(auth);
        users.bumpTokenVersion(id);
        audit.record(auth.getName(), "LOGOUT", null, null);
    }

    private LoginResponse respond(UserAccount user) {
        JwtSupport.IssuedToken t = jwt.issue(user);
        return new LoginResponse(t.token(), t.expiresAt(), view(user));
    }

    private static UserView view(UserAccount u) {
        return new UserView(u.id(), u.email(), u.role(), u.mustChangePassword());
    }

    public static UUID userId(Authentication auth) {
        if (auth instanceof JwtAuthenticationToken jwtAuth) {
            return UUID.fromString(jwtAuth.getToken().getSubject());
        }
        throw new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHENTICATED", "Sign in required");
    }
}
