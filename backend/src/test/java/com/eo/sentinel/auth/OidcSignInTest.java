package com.eo.sentinel.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;
import jakarta.servlet.http.Cookie;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.MultiValueMap;
import org.springframework.web.util.UriComponentsBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The whole single sign-on flow against a small OpenID Connect provider running inside the test. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
class OidcSignInTest {

    private static final String CLIENT = "eo-test-client";
    private static final RSAKey KEY = key();
    private static final RSAKey OTHER_KEY = key();
    private static final HttpServer PROVIDER = startProvider();
    private static final String ISSUER = "http://127.0.0.1:" + PROVIDER.getAddress().getPort();

    private static volatile String idToken;
    private static volatile String lastTokenRequest;

    @Autowired MockMvc mvc;
    @Autowired JsonMapper mapper;
    @Autowired UserStore users;
    @Autowired PasswordEncoder encoder;
    @Autowired JwtSupport jwt;

    private record Started(String state, String nonce, String challenge, Cookie cookie) {
    }

    @DynamicPropertySource
    static void sso(DynamicPropertyRegistry r) {
        r.add("eo.oidc.issuer", () -> ISSUER);
        r.add("eo.oidc.client-id", () -> CLIENT);
        r.add("eo.oidc.client-secret", () -> "test-client-secret");
        r.add("eo.oidc.email-domain", () -> "example.test");
        r.add("eo.oidc.provider-name", () -> "TestID");
        r.add("eo.public-url", () -> "https://sentinel.example.test/");
    }

    @AfterAll
    static void stop() {
        PROVIDER.stop(0);
    }

    @BeforeEach
    void reset() {
        idToken = null;
        lastTokenRequest = null;
    }

    // ------------------------------------------------------------------ helpers

    private static RSAKey key() {
        try {
            return new RSAKeyGenerator(2048).keyID("k1").generate();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static HttpServer startProvider() {
        try {
            HttpServer s = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0);
            String base = "http://127.0.0.1:" + s.getAddress().getPort();
            s.createContext("/", x -> {
                String path = x.getRequestURI().getPath();
                String body = switch (path) {
                    case "/.well-known/openid-configuration" -> """
                            {"issuer":"%1$s","authorization_endpoint":"%1$s/auth","token_endpoint":"%1$s/auth/token",
                             "jwks_uri":"%1$s/jwks"}""".formatted(base);
                    case "/jwks" -> new JWKSet(KEY.toPublicJWK()).toString();
                    case "/auth/token" -> {
                        lastTokenRequest = new String(x.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                        yield idToken == null ? "{}" : "{\"id_token\":\"" + idToken + "\"}";
                    }
                    default -> "{}";
                };
                byte[] out = body.getBytes(StandardCharsets.UTF_8);
                x.getResponseHeaders().add("Content-Type", "application/json");
                x.sendResponseHeaders(200, out.length);
                x.getResponseBody().write(out);
                x.close();
            });
            s.start();
            return s;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private Started start() throws Exception {
        MockHttpServletResponse r = mvc.perform(get("/api/auth/sso/start")).andExpect(status().isFound())
                .andReturn().getResponse();
        MultiValueMap<String, String> q = UriComponentsBuilder.fromUriString(r.getHeader("Location")).build()
                .getQueryParams();
        assertThat(r.getHeader("Location")).startsWith(ISSUER + "/auth?")
                .contains("redirect_uri=https%3A%2F%2Fsentinel.example.test%2Fauth%2Fcallback");
        assertThat(r.getHeader("Set-Cookie")).contains("HttpOnly", "Secure", "SameSite=Lax", "Path=/;")
                .doesNotContain("Domain");
        return new Started(q.getFirst("state"), q.getFirst("nonce"), q.getFirst("code_challenge"),
                new Cookie("__Host-eo_sso", r.getCookie("__Host-eo_sso").getValue()));
    }

    private static JWTClaimsSet.Builder claims(String email, String nonce) {
        Instant now = Instant.now();
        return new JWTClaimsSet.Builder().issuer(ISSUER).audience(CLIENT).subject("person-1").issueTime(Date.from(now))
                .expirationTime(Date.from(now.plusSeconds(300))).claim("nonce", nonce).claim("email", email)
                .claim("email_verified", true);
    }

    private static String sign(JWTClaimsSet.Builder claims, RSAKey key) throws Exception {
        SignedJWT t = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID("k1").build(), claims.build());
        t.sign(new RSASSASigner(key));
        return t.serialize();
    }

    private ResultActions callback(String state, Cookie cookie) throws Exception {
        var req = post("/api/auth/sso/callback").contentType(MediaType.APPLICATION_JSON)
                .content("{\"code\":\"the-code\",\"state\":\"" + state + "\"}");
        return mvc.perform(cookie == null ? req : req.cookie(cookie));
    }

    private JsonNode signIn(String email) throws Exception {
        Started s = start();
        idToken = sign(claims(email, s.nonce()), KEY);
        return mapper.readTree(callback(s.state(), s.cookie()).andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString());
    }

    // ------------------------------------------------------------------ tests

    @Test
    void aNewPersonGetsAReadOnlyAccount() throws Exception {
        JsonNode session = signIn("New.Person@Example.test");

        assertThat(session.get("user").get("email").asString()).isEqualTo("new.person@example.test");
        assertThat(session.get("user").get("role").asString()).isEqualTo("VIEWER");
        String bearer = "Bearer " + session.get("token").asString();
        mvc.perform(get("/api/incidents").header("Authorization", bearer)).andExpect(status().isOk());
        mvc.perform(get("/api/users").header("Authorization", bearer)).andExpect(status().isForbidden());
        mvc.perform(post("/api/runners").header("Authorization", bearer).contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"nope\"}")).andExpect(status().isForbidden());

        // Signing in again uses the same account.
        assertThat(signIn("new.person@example.test").get("user").get("id")).isEqualTo(session.get("user").get("id"));
    }

    @Test
    void anExistingAdministratorKeepsTheRoleAndIsNotAskedForAPassword() throws Exception {
        users.create("boss@example.test", encoder.encode("temporary-password"), "ADMIN", true);

        JsonNode session = signIn("Boss@example.test");

        assertThat(session.get("user").get("role").asString()).isEqualTo("ADMIN");
        assertThat(session.get("user").get("mustChangePassword").asBoolean()).isFalse();
        mvc.perform(get("/api/users").header("Authorization", "Bearer " + session.get("token").asString()))
                .andExpect(status().isOk());
    }

    @Test
    void theCodeIsExchangedWithTheMatchingPkceVerifier() throws Exception {
        Started s = start();
        idToken = sign(claims("pkce@example.test", s.nonce()), KEY);
        callback(s.state(), s.cookie()).andExpect(status().isOk());

        Map<String, String> form = UriComponentsBuilder.fromUriString("?" + lastTokenRequest).build().getQueryParams()
                .toSingleValueMap();
        assertThat(form).containsEntry("code", "the-code").containsEntry("client_id", CLIENT);
        byte[] hash = MessageDigest.getInstance("SHA-256")
                .digest(form.get("code_verifier").getBytes(StandardCharsets.US_ASCII));
        assertThat(Base64.getUrlEncoder().withoutPadding().encodeToString(hash)).isEqualTo(s.challenge());
    }

    @Test
    void otherDomainsUnverifiedAndDisabledAccountsAreRefused() throws Exception {
        for (String email : new String[] {"x@elsewhere.test", "x@evil-example.test", "x@example.test.evil.com"}) {
            Started s = start();
            idToken = sign(claims(email, s.nonce()), KEY);
            callback(s.state(), s.cookie()).andExpect(status().isForbidden());
            assertThat(users.findByEmail(email)).isEmpty();
        }
        Started s = start();
        idToken = sign(claims("unverified@example.test", s.nonce()).claim("email_verified", false), KEY);
        callback(s.state(), s.cookie()).andExpect(status().isForbidden());

        UserAccount gone = users.create("gone@example.test", encoder.encode("whatever-123"), "VIEWER", false);
        users.setEnabled(gone.id(), false);
        s = start();
        idToken = sign(claims("gone@example.test", s.nonce()), KEY);
        callback(s.state(), s.cookie()).andExpect(status().isForbidden());
    }

    @Test
    void forgedOrMismatchedAnswersAreRefused() throws Exception {
        Started s = start();
        idToken = sign(claims("a@example.test", s.nonce()), KEY);
        callback(s.state(), null).andExpect(status().isBadRequest());
        callback("another-state", s.cookie()).andExpect(status().isBadRequest());

        idToken = sign(claims("a@example.test", "another-nonce"), KEY);
        callback(s.state(), s.cookie()).andExpect(status().isBadRequest());
        idToken = sign(claims("a@example.test", s.nonce()), OTHER_KEY);
        callback(s.state(), s.cookie()).andExpect(status().isBadRequest());
        idToken = sign(claims("a@example.test", s.nonce()).audience("another-client"), KEY);
        callback(s.state(), s.cookie()).andExpect(status().isBadRequest());
        idToken = sign(claims("a@example.test", s.nonce()).issuer("https://evil.example"), KEY);
        callback(s.state(), s.cookie()).andExpect(status().isBadRequest());
        idToken = sign(claims("a@example.test", s.nonce())
                .expirationTime(Date.from(Instant.now().minusSeconds(600))), KEY);
        callback(s.state(), s.cookie()).andExpect(status().isBadRequest());
        idToken = null;
        callback(s.state(), s.cookie()).andExpect(status().isBadRequest());

        assertThat(users.findByEmail("a@example.test")).isEmpty();
    }

    @Test
    void theSignInCookieIsNotASession() throws Exception {
        mvc.perform(get("/api/incidents").header("Authorization", "Bearer " + start().cookie().getValue()))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void passwordsAreNotASecondWayIn() throws Exception {
        UserAccount guest = users.create("guest@elsewhere.test", encoder.encode("shared-password-1"), "VIEWER", false);
        String bearer = "Bearer " + jwt.issue(guest, true).token();
        String oldPasswordSession = "Bearer " + jwt.issue(guest, false).token();
        mvc.perform(get("/api/incidents").header("Authorization", bearer)).andExpect(status().isOk());
        mvc.perform(get("/api/incidents").header("Authorization", oldPasswordSession))
                .andExpect(status().isUnauthorized());

        assertThat(mvc.perform(get("/api/auth/options")).andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString()).contains("TestID");
        mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"guest@elsewhere.test\",\"password\":\"shared-password-1\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/auth/change-password").header("Authorization", bearer)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"currentPassword\":\"shared-password-1\",\"newPassword\":\"another-password-1\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/auth/forgot-password").contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"guest@elsewhere.test\"}")).andExpect(status().isForbidden());
        mvc.perform(post("/api/auth/reset-password").contentType(MediaType.APPLICATION_JSON)
                .content("{\"token\":\"t\",\"newPassword\":\"another-password-1\"}")).andExpect(status().isForbidden());
    }

    @Test
    void singleSignOnNeedsAnEmailDomain() {
        assertThatThrownBy(() -> new OidcSignIn(ISSUER, CLIENT, "secret", " ", "", "http://localhost", jwt, null))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("OIDC_EMAIL_DOMAIN");
        assertThat(new OidcSignIn(ISSUER, CLIENT, "", "", "", "http://localhost", jwt, null).enabled()).isFalse();
    }
}
