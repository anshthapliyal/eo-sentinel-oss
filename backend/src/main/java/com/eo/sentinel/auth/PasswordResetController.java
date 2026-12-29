package com.eo.sentinel.auth;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Public endpoints for "forgot password". Neither needs a session, and neither confirms an account exists. */
@RestController
@RequestMapping("/api/auth")
public class PasswordResetController {

    public record ForgotRequest(@NotBlank @Email @Size(max = 254) String email) {
    }

    public record ResetRequest(@NotBlank @Size(max = 200) String token,
            @NotBlank @Size(min = 12, max = 200) String newPassword) {
    }

    private final PasswordResetService service;
    private final OidcSignIn oidc;

    public PasswordResetController(PasswordResetService service, OidcSignIn oidc) {
        this.service = service;
        this.oidc = oidc;
    }

    /** Always 202 with the same text, so this cannot be used to find out who has an account. */
    @PostMapping("/forgot-password")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public Map<String, String> forgot(@Valid @RequestBody ForgotRequest req, HttpServletRequest http) {
        oidc.requirePasswordSignIn();
        service.requestReset(req.email(), http.getRemoteAddr());
        return Map.of("message", "If an account exists for that email, a reset link has been sent.");
    }

    @PostMapping("/reset-password")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void reset(@Valid @RequestBody ResetRequest req) {
        oidc.requirePasswordSignIn();
        service.reset(req.token(), req.newPassword());
    }
}
