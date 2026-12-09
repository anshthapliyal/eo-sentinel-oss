package com.eo.sentinel.auth;

import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.mail.javamail.JavaMailSender;

/**
 * Chooses how reset links are delivered. With SPRING_MAIL_HOST and MAIL_FROM set, mail goes out over SMTP;
 * otherwise reset requests are accepted but nothing can be delivered, and a warning says why. Note that
 * Render's free plan blocks outbound ports 25, 465 and 587, so a relay on another port (often 2525) or a
 * paid plan is needed there.
 */
@Configuration
public class MailConfig {

    private static final Logger log = LoggerFactory.getLogger(MailConfig.class);

    @Bean
    PasswordResetMailer passwordResetMailer(ObjectProvider<JavaMailSender> sender,
            @Value("${eo.mail.from:}") String from) {
        JavaMailSender s = sender.getIfAvailable();
        if (s == null || from.isBlank()) {
            log.warn("Email is not configured (set SPRING_MAIL_HOST and MAIL_FROM): password reset links "
                    + "cannot be delivered");
            return (to, link, validFor) -> log.warn("A password reset was requested for an account, but email "
                    + "is not configured, so no link was sent");
        }
        return new SmtpPasswordResetMailer(s, from);
    }

    /** Sends mail off the request thread so a slow or blocked SMTP server never delays (or reveals) anything. */
    @Bean
    @Qualifier("mailExecutor")
    Executor mailExecutor() {
        return Executors.newVirtualThreadPerTaskExecutor();
    }

}
