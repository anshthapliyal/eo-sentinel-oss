package com.eo.sentinel.auth;

import java.time.Duration;

/** Delivers a password reset link. The SMTP implementation is used when mail is configured. */
public interface PasswordResetMailer {

    /** Sends the link; may throw on delivery problems (the caller logs them and never tells the requester). */
    void send(String toEmail, String resetLink, Duration validFor);
}
