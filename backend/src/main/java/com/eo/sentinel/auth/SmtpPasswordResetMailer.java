package com.eo.sentinel.auth;

import java.time.Duration;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;

/** Sends the reset link as a plain-text email through the configured SMTP server. */
public class SmtpPasswordResetMailer implements PasswordResetMailer {

    private final JavaMailSender sender;
    private final String from;

    public SmtpPasswordResetMailer(JavaMailSender sender, String from) {
        this.sender = sender;
        this.from = from;
    }

    @Override
    public void send(String toEmail, String resetLink, Duration validFor) {
        SimpleMailMessage message = new SimpleMailMessage();
        message.setFrom(from);
        message.setTo(toEmail);
        message.setSubject("Reset your EO Sentinel password");
        message.setText("""
                Someone asked to reset the password for your EO Sentinel account.

                To choose a new password, open this link within %d minutes. It works once:

                %s

                If you did not ask for this, ignore this email: your password stays as it is.
                """.formatted(validFor.toMinutes(), resetLink));
        sender.send(message);
    }
}
