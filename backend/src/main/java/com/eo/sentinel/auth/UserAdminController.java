package com.eo.sentinel.auth;

import com.eo.sentinel.auth.UserStore.UserSummary;
import com.eo.sentinel.common.ApiException;
import com.eo.sentinel.common.AuditLog;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.security.SecureRandom;
import java.util.List;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Administrators add people (for example a read-only guest), disable them, and reset their password. The
 * server generates each password and returns it once, like a runner key; only its hash is stored.
 */
@RestController
@RequestMapping("/api/users")
@PreAuthorize("hasRole('ADMIN')")
public class UserAdminController {

    public record CreateUserRequest(@NotBlank @Email @Size(max = 254) String email,
            @NotBlank @Pattern(regexp = "ADMIN|VIEWER", message = "must be ADMIN or VIEWER") String role,
            Boolean mustChangePassword) {
    }

    public record ResetPasswordRequest(Boolean mustChangePassword) {
    }

    /** {@code password} is shown to the administrator once and never stored in clear. */
    public record UserWithPassword(UserSummary user, String password) {
    }

    /** No look-alike characters (0/O, 1/l/I), so a password read off a screen is typed correctly. */
    private static final String ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789";
    private static final int PASSWORD_LENGTH = 16;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final UserStore users;
    private final PasswordEncoder encoder;
    private final AuditLog audit;

    public UserAdminController(UserStore users, PasswordEncoder encoder, AuditLog audit) {
        this.users = users;
        this.encoder = encoder;
        this.audit = audit;
    }

    @GetMapping
    public List<UserSummary> list() {
        return users.summaries();
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public UserWithPassword create(Authentication auth, @Valid @RequestBody CreateUserRequest req) {
        if (users.findByEmail(req.email().trim()).isPresent()) {
            throw ApiException.conflict("EMAIL_TAKEN", "A user with this email already exists");
        }
        String password = generatePassword();
        boolean mustChange = req.mustChangePassword() == null || req.mustChangePassword();
        UserAccount created;
        try { // still caught: two admins adding the same email at once
            created = users.create(req.email(), encoder.encode(password), req.role(), mustChange);
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict("EMAIL_TAKEN", "A user with this email already exists");
        }
        audit.record(auth.getName(), "USER_CREATED", created.id().toString(), created.email() + " " + req.role());
        return new UserWithPassword(users.summary(created.id()).orElseThrow(), password);
    }

    @PostMapping("/{id}/disable")
    public UserSummary disable(Authentication auth, @PathVariable UUID id) {
        if (id.equals(AuthController.userId(auth))) {
            throw ApiException.badRequest("CANNOT_DISABLE_SELF", "You cannot disable your own account");
        }
        return setEnabled(auth, id, false);
    }

    @PostMapping("/{id}/enable")
    public UserSummary enable(Authentication auth, @PathVariable UUID id) {
        return setEnabled(auth, id, true);
    }

    @PostMapping("/{id}/reset-password")
    public UserWithPassword resetPassword(Authentication auth, @PathVariable UUID id,
            @RequestBody(required = false) ResetPasswordRequest req) {
        if (id.equals(AuthController.userId(auth))) {
            throw ApiException.badRequest("USE_CHANGE_PASSWORD", "Change your own password from your account instead");
        }
        String password = generatePassword();
        boolean mustChange = req == null || req.mustChangePassword() == null || req.mustChangePassword();
        if (!users.resetPassword(id, encoder.encode(password), mustChange)) {
            throw ApiException.notFound("User");
        }
        audit.record(auth.getName(), "USER_PASSWORD_RESET", id.toString(), null);
        return new UserWithPassword(users.summary(id).orElseThrow(), password);
    }

    private UserSummary setEnabled(Authentication auth, UUID id, boolean enabled) {
        if (!users.setEnabled(id, enabled)) {
            throw ApiException.notFound("User");
        }
        audit.record(auth.getName(), enabled ? "USER_ENABLED" : "USER_DISABLED", id.toString(), null);
        return users.summary(id).orElseThrow();
    }

    static String generatePassword() {
        StringBuilder sb = new StringBuilder(PASSWORD_LENGTH);
        for (int i = 0; i < PASSWORD_LENGTH; i++) {
            sb.append(ALPHABET.charAt(RANDOM.nextInt(ALPHABET.length())));
        }
        return sb.toString();
    }
}
