package com.eo.sentinel.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@TestPropertySource(properties = "eo.public-url=https://sentinel.test/")
@Import(PasswordResetTest.Capture.class)
@Transactional
class PasswordResetTest {

    record Sent(String to, String link, Duration validFor) {
    }

    /** Records mail instead of sending it, so a test can follow the real link. */
    static class CapturingMailer implements PasswordResetMailer {
        final List<Sent> sent = new CopyOnWriteArrayList<>();

        @Override
        public void send(String toEmail, String resetLink, Duration validFor) {
            sent.add(new Sent(toEmail, resetLink, validFor));
        }
    }

    @TestConfiguration
    static class Capture {
        @Bean
        @Primary
        CapturingMailer capturingMailer() {
            return new CapturingMailer();
        }
    }

    private static final String OLD_PASSWORD = "old-password-1234";
    private static final String NEW_PASSWORD = "brand-new-password-5678";

    @Autowired MockMvc mvc;
    @Autowired JsonMapper mapper;
    @Autowired UserStore users;
    @Autowired PasswordEncoder encoder;
    @Autowired JdbcClient jdbc;
    @Autowired CapturingMailer mailer;

    /** Each test uses its own address: requests are rate limited per address for the life of the app. */
    private String newUser(String role, boolean enabled) {
        String email = "reset-" + UUID.randomUUID() + "@example.test";
        users.create(email, encoder.encode(OLD_PASSWORD), role, false);
        if (!enabled) {
            jdbc.sql("update users set enabled = false where lower(email) = ?").param(email).update();
        }
        return email;
    }

    /** Requests are limited per client address too, so each call comes from its own address unless a test says so. */
    private static String randomIp() {
        var r = java.util.concurrent.ThreadLocalRandom.current();
        return "10." + r.nextInt(256) + "." + r.nextInt(256) + "." + (1 + r.nextInt(254));
    }

    private MvcResult forgot(String email) throws Exception {
        return forgot(email, randomIp());
    }

    private MvcResult forgot(String email, String ip) throws Exception {
        return mvc.perform(post("/api/auth/forgot-password").contentType(MediaType.APPLICATION_JSON)
                .with(request -> {
                    request.setRemoteAddr(ip);
                    return request;
                }).content("{\"email\":\"" + email + "\"}")).andExpect(status().isAccepted()).andReturn();
    }

    private String tokenIn(Sent sent) {
        String raw = sent.link().substring(sent.link().indexOf("token=") + 6);
        return URLDecoder.decode(raw, StandardCharsets.UTF_8);
    }

    private Sent awaitMailTo(String email) {
        await().atMost(Duration.ofSeconds(5)).until(() -> mailer.sent.stream().anyMatch(s -> s.to().equals(email)));
        return mailer.sent.stream().filter(s -> s.to().equals(email)).reduce((a, b) -> b).orElseThrow();
    }

    private int resetStatus(String token, String password) throws Exception {
        return mvc.perform(post("/api/auth/reset-password").contentType(MediaType.APPLICATION_JSON)
                .content("{\"token\":\"" + token + "\",\"newPassword\":\"" + password + "\"}"))
                .andReturn().getResponse().getStatus();
    }

    private int loginStatus(String email, String password) throws Exception {
        return mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"" + email + "\",\"password\":\"" + password + "\"}"))
                .andReturn().getResponse().getStatus();
    }

    @Test
    void theAnswerIsTheSameWhetherOrNotTheAccountExists() throws Exception {
        String real = newUser("ADMIN", true);

        String known = forgot(real).getResponse().getContentAsString();
        String unknown = forgot("nobody-" + UUID.randomUUID() + "@example.test").getResponse().getContentAsString();

        assertThat(unknown).isEqualTo(known);
        assertThat(known).contains("If an account exists");
        awaitMailTo(real);
        assertThat(mailer.sent).noneMatch(s -> s.to().startsWith("nobody-"));
    }

    @Test
    void theEmailedLinkResetsThePasswordOnceAndEndsOldSessions() throws Exception {
        String email = newUser("ADMIN", true);
        MvcResult login = mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"" + email + "\",\"password\":\"" + OLD_PASSWORD + "\"}"))
                .andExpect(status().isOk()).andReturn();
        String oldToken = mapper.readTree(login.getResponse().getContentAsString()).get("token").asString();

        forgot(email);
        Sent mail = awaitMailTo(email);
        assertThat(mail.link()).startsWith("https://sentinel.test/reset-password?token=");
        assertThat(mail.validFor()).isEqualTo(Duration.ofMinutes(30));
        String token = tokenIn(mail);

        assertThat(resetStatus(token, NEW_PASSWORD)).isEqualTo(204);

        assertThat(loginStatus(email, NEW_PASSWORD)).isEqualTo(200);
        assertThat(loginStatus(email, OLD_PASSWORD)).isEqualTo(401);
        mvc.perform(get("/api/auth/me").header("Authorization", "Bearer " + oldToken))
                .andExpect(status().isUnauthorized());
        assertThat(resetStatus(token, "another-password-9012")).isEqualTo(400);
        assertThat(loginStatus(email, NEW_PASSWORD)).isEqualTo(200);
    }

    @Test
    void aResetAlsoClearsAForcedPasswordChange() throws Exception {
        String email = newUser("VIEWER", true);
        jdbc.sql("update users set must_change_password = true where lower(email) = ?").param(email).update();

        forgot(email);
        resetStatus(tokenIn(awaitMailTo(email)), NEW_PASSWORD);

        MvcResult login = mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"" + email + "\",\"password\":\"" + NEW_PASSWORD + "\"}")).andReturn();
        assertThat(mapper.readTree(login.getResponse().getContentAsString()).path("user")
                .path("mustChangePassword").asBoolean()).isFalse();
    }

    @Test
    void expiredUnknownAndMalformedLinksAreRefused() throws Exception {
        String email = newUser("ADMIN", true);
        forgot(email);
        String token = tokenIn(awaitMailTo(email));
        jdbc.sql("update password_reset_tokens set expires_at = now() - interval '1 minute'").update();

        MvcResult expired = mvc.perform(post("/api/auth/reset-password").contentType(MediaType.APPLICATION_JSON)
                .content("{\"token\":\"" + token + "\",\"newPassword\":\"" + NEW_PASSWORD + "\"}"))
                .andExpect(status().isBadRequest()).andReturn();
        JsonNode body = mapper.readTree(expired.getResponse().getContentAsString());
        assertThat(body.path("code").asString()).isEqualTo("INVALID_RESET_LINK");
        assertThat(resetStatus("not-a-real-token", NEW_PASSWORD)).isEqualTo(400);
        assertThat(resetStatus(token, "short")).isEqualTo(400);
        assertThat(loginStatus(email, OLD_PASSWORD)).isEqualTo(200);
    }

    @Test
    void askingAgainReplacesTheEarlierLink() throws Exception {
        String email = newUser("ADMIN", true);
        forgot(email);
        String first = tokenIn(awaitMailTo(email));
        forgot(email);
        await().atMost(Duration.ofSeconds(5)).until(() -> mailer.sent.stream().filter(s -> s.to().equals(email)).count() == 2);
        String second = tokenIn(mailer.sent.stream().filter(s -> s.to().equals(email)).reduce((a, b) -> b).orElseThrow());

        assertThat(first).isNotEqualTo(second);
        assertThat(resetStatus(first, NEW_PASSWORD)).isEqualTo(400);
        assertThat(resetStatus(second, NEW_PASSWORD)).isEqualTo(204);
    }

    @Test
    void tokensAreStoredOnlyAsHashes() throws Exception {
        String email = newUser("ADMIN", true);
        forgot(email);
        String token = tokenIn(awaitMailTo(email));

        List<String> stored = jdbc.sql("select token_hash from password_reset_tokens").query(String.class).list();

        assertThat(stored).isNotEmpty().noneMatch(h -> h.contains(token)).allMatch(h -> h.trim().length() == 64);
    }

    @Test
    void requestsAreRateLimitedPerAddressWithoutTellingTheCaller() throws Exception {
        String email = newUser("ADMIN", true);

        for (int i = 0; i < 5; i++) {
            forgot(email);
        }

        await().atMost(Duration.ofSeconds(5)).until(
                () -> mailer.sent.stream().filter(s -> s.to().equals(email)).count() == 3);
        Thread.sleep(300);
        assertThat(mailer.sent.stream().filter(s -> s.to().equals(email)).count()).isEqualTo(3);
    }

    @Test
    void disabledAccountsGetNoLink() throws Exception {
        String disabled = newUser("ADMIN", false);
        String active = newUser("ADMIN", true);

        forgot(disabled);
        forgot(active);

        awaitMailTo(active);
        assertThat(mailer.sent).noneMatch(s -> s.to().equals(disabled));
    }

    @Test
    void responsesTellBrowsersNotToLeakTheTokenInAReferer() throws Exception {
        mvc.perform(get("/actuator/health")).andExpect(header().string("Referrer-Policy", "no-referrer"));
    }

    @Test
    void smtpMailerWritesAClearMessageWithTheLink() {
        JavaMailSender sender = mock(JavaMailSender.class);

        new SmtpPasswordResetMailer(sender, "sentinel@example.test")
                .send("ravi@example.test", "https://sentinel.test/reset-password?token=abc", Duration.ofMinutes(30));

        ArgumentCaptor<SimpleMailMessage> captor = ArgumentCaptor.forClass(SimpleMailMessage.class);
        verify(sender).send(captor.capture());
        SimpleMailMessage m = captor.getValue();
        assertThat(m.getFrom()).isEqualTo("sentinel@example.test");
        assertThat(m.getTo()).containsExactly("ravi@example.test");
        assertThat(m.getSubject()).contains("Reset your EO Sentinel password");
        assertThat(m.getText()).contains("https://sentinel.test/reset-password?token=abc").contains("30 minutes")
                .contains("ignore this email");
    }

    @Test
    void oneClientIsLimitedAcrossDifferentAddresses() throws Exception {
        String ip = randomIp();
        List<String> emails = new java.util.ArrayList<>();
        for (int i = 0; i < 12; i++) {
            emails.add(newUser("ADMIN", true));
        }

        for (String email : emails) {
            forgot(email, ip);
        }

        await().atMost(Duration.ofSeconds(5)).until(() -> emails.stream().filter(
                e -> mailer.sent.stream().anyMatch(s -> s.to().equals(e))).count() == 10);
        Thread.sleep(300);
        assertThat(emails.stream().filter(e -> mailer.sent.stream().anyMatch(s -> s.to().equals(e))).count())
                .isEqualTo(10);
    }
}
