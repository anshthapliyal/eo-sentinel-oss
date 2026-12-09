package com.eo.sentinel.auth;

import java.util.UUID;

public record UserAccount(UUID id, String email, String passwordHash, String role, boolean enabled,
        boolean mustChangePassword, int tokenVersion) {
}
