package com.eo.sentinel.auth;

import com.eo.sentinel.common.ApiException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.Locale;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * Sign-in through an OpenID Connect provider (authorization code flow with PKCE). It is on when OIDC_ISSUER,
 * OIDC_CLIENT_ID and OIDC_CLIENT_SECRET are all set, and it then replaces password sign-in. This class only
 * establishes a trusted email address; {@link AuthController} decides what that person may do.
 *
 * <p>The state, nonce and PKCE verifier of a sign-in in progress travel in a signed, short-lived, HttpOnly
 * cookie, so nothing is kept on the server and a callback only works in the browser that started it.
 */
@Component
public class OidcSignIn {

    public static final Duration PENDING_LIFETIME = Duration.ofMinutes(10);
    private static final String PENDING_KIND = "sso-pending";
    private static final Logger log = LoggerFactory.getLogger(OidcSignIn.class);
    private static final SecureRandom RANDOM = new SecureRandom();

    /** Where to send the browser, and the signed cookie value to set with it. */
    public record Start(URI location, String pending) {
    }

    private record Provider(String authorizationEndpoint, String tokenEndpoint, JwtDecoder idTokens) {
    }

    private final String issuer;
    private final String clientId;
    private final String clientSecret;
    private final String emailDomain;
    private final String providerName;
    private final String publicUrl;
    private final JwtSupport jwt;
    private final JwtDecoder ownTokens;
    private final SimpleClientHttpRequestFactory http = new SimpleClientHttpRequestFactory();
    private final RestClient rest;
    private volatile Provider provider;

    public OidcSignIn(@Value("${eo.oidc.issuer:}") String issuer, @Value("${eo.oidc.client-id:}") String clientId,
            @Value("${eo.oidc.client-secret:}") String clientSecret,
            @Value("${eo.oidc.email-domain:}") String emailDomain,
            @Value("${eo.oidc.provider-name:}") String providerName, @Value("${eo.public-url}") String publicUrl,
            JwtSupport jwt, JwtDecoder ownTokens) {
        this.issuer = issuer.trim();
        this.clientId = clientId.trim();
        this.clientSecret = clientSecret.trim();
        this.emailDomain = emailDomain.trim().toLowerCase(Locale.ROOT);
        this.providerName = providerName.isBlank() ? "single sign-on" : providerName.trim();
        this.publicUrl = publicUrl.trim().replaceAll("/+$", "");
        this.jwt = jwt;
        this.ownTokens = ownTokens;
        this.http.setConnectTimeout(Duration.ofSeconds(8));
        this.http.setReadTimeout(Duration.ofSeconds(10));
        this.rest = RestClient.builder().requestFactory(http).build();
        if (enabled() && this.emailDomain.isEmpty()) {
            // Everyone who signs in gets read access, so a public provider without a domain would open the site.
            throw new IllegalStateException("OIDC_EMAIL_DOMAIN must be set when single sign-on is on");
        }
        log.info("Dashboard sign-in: {}", enabled() ? "OpenID Connect via " + this.issuer : "email and password");
    }

    public boolean enabled() {
        return !issuer.isEmpty() && !clientId.isEmpty() && !clientSecret.isEmpty();
    }

    public String providerName() {
        return providerName;
    }

    public boolean secureCookies() {
        return publicUrl.startsWith("https://");
    }

    /** Password endpoints call this first: with single sign-on on, passwords are not a second way in. */
    public void requirePasswordSignIn() {
        if (enabled()) {
            throw new ApiException(HttpStatus.FORBIDDEN, "PASSWORD_SIGN_IN_OFF",
                    "Password sign-in is off. Sign in with " + providerName + " instead.");
        }
    }

    public Start start() {
        requireEnabled();
        Provider p = provider();
        String state = random();
        String nonce = random();
        String verifier = random();
        URI location = UriComponentsBuilder.fromUriString(p.authorizationEndpoint())
                .queryParam("response_type", "code")
                .queryParam("client_id", "{client}")
                .queryParam("redirect_uri", "{redirect}")
                .queryParam("scope", "{scope}")
                .queryParam("state", state)
                .queryParam("nonce", nonce)
                .queryParam("code_challenge", sha256(verifier))
                .queryParam("code_challenge_method", "S256")
                .encode()
                .buildAndExpand(Map.of("client", clientId, "redirect", redirectUri(), "scope", "openid email profile"))
                .toUri();
        return new Start(location, jwt.sign(
                Map.of("kind", PENDING_KIND, "state", state, "nonce", nonce, "verifier", verifier), PENDING_LIFETIME));
    }

    /** Exchanges the code and returns the verified, lower-case email address of the person who signed in. */
    public String finish(String pendingCookie, String code, String state) {
        requireEnabled();
        Jwt pending = readPending(pendingCookie, state);
        Provider p = provider();
        Jwt idToken;
        try {
            idToken = p.idTokens().decode(exchange(p, code, pending.getClaimAsString("verifier")));
        } catch (JwtException e) {
            log.warn("Rejected an ID token from {}: {}", issuer, e.getMessage());
            throw failed("The answer from " + providerName + " is not valid. Try again.");
        }
        if (!pending.getClaimAsString("nonce").equals(idToken.getClaimAsString("nonce"))) {
            throw failed("The answer from " + providerName + " is not valid. Try again.");
        }
        return allowedEmail(idToken);
    }

    private Jwt readPending(String cookie, String state) {
        if (cookie != null && !cookie.isBlank()) {
            try {
                Jwt pending = ownTokens.decode(cookie);
                if (PENDING_KIND.equals(pending.getClaimAsString("kind"))
                        && state.equals(pending.getClaimAsString("state"))) {
                    return pending;
                }
            } catch (JwtException e) {
                // expired or tampered with: same answer as a missing cookie
            }
        }
        throw failed("This sign-in took too long or was started in another browser. Try again.");
    }

    private String exchange(Provider p, String code, String verifier) {
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("grant_type", "authorization_code");
        form.add("client_id", clientId);
        form.add("client_secret", clientSecret);
        form.add("code", code);
        form.add("redirect_uri", redirectUri());
        form.add("code_verifier", verifier);
        Map<?, ?> tokens;
        try {
            tokens = rest.post().uri(URI.create(p.tokenEndpoint())).contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .accept(MediaType.APPLICATION_JSON).body(form).retrieve().body(Map.class);
        } catch (RestClientException e) {
            log.warn("Token exchange with {} failed: {}", issuer, e.getClass().getSimpleName());
            throw failed(providerName + " did not accept the sign-in. Try again.");
        }
        if (tokens == null || !(tokens.get("id_token") instanceof String idToken)) {
            throw failed(providerName + " did not accept the sign-in. Try again.");
        }
        return idToken;
    }

    private String allowedEmail(Jwt idToken) {
        String email = idToken.getClaimAsString("email");
        email = email == null ? "" : email.trim().toLowerCase(Locale.ROOT);
        boolean unverified = "false".equalsIgnoreCase(String.valueOf(idToken.getClaims().get("email_verified")));
        if (unverified || email.length() > 254 || email.indexOf('@') < 1 || !email.endsWith("@" + emailDomain)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "ACCOUNT_NOT_ALLOWED",
                    "Only verified @" + emailDomain + " accounts can sign in.");
        }
        return email;
    }

    /** Read on first use, not at start-up, so the site still starts while the provider is down. */
    private Provider provider() {
        Provider p = provider;
        if (p != null) {
            return p;
        }
        try {
            Map<?, ?> d = rest.get().uri(URI.create(issuer.replaceAll("/+$", "") + "/.well-known/openid-configuration"))
                    .accept(MediaType.APPLICATION_JSON).retrieve().body(Map.class);
            if (d == null || !issuer.equals(d.get("issuer"))) {
                throw new IllegalStateException("unexpected issuer in the discovery document");
            }
            NimbusJwtDecoder decoder = NimbusJwtDecoder.withJwkSetUri(endpoint(d, "jwks_uri"))
                    .restOperations(new RestTemplate(http)).build();
            decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
                    JwtValidators.createDefaultWithIssuer(issuer), audienceIsThisClient()));
            p = new Provider(endpoint(d, "authorization_endpoint"), endpoint(d, "token_endpoint"), decoder);
        } catch (RestClientException | IllegalStateException e) {
            log.warn("Cannot read the sign-in settings of {}: {}", issuer, e.getMessage());
            throw new ApiException(HttpStatus.BAD_GATEWAY, "SSO_UNAVAILABLE",
                    "Cannot reach " + providerName + " right now. Try again in a few minutes.");
        }
        provider = p;
        return p;
    }

    private OAuth2TokenValidator<Jwt> audienceIsThisClient() {
        return token -> token.getAudience() != null && token.getAudience().contains(clientId)
                ? OAuth2TokenValidatorResult.success()
                : OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token", "wrong audience", null));
    }

    private static String endpoint(Map<?, ?> discovery, String name) {
        if (discovery.get(name) instanceof String s && !s.isBlank()) {
            return s;
        }
        throw new IllegalStateException("no " + name + " in the discovery document");
    }

    private String redirectUri() {
        return publicUrl + "/auth/callback";
    }

    private void requireEnabled() {
        if (!enabled()) {
            throw ApiException.notFound("Single sign-on");
        }
    }

    private static ApiException failed(String message) {
        return ApiException.badRequest("SSO_FAILED", message);
    }

    static String random() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String sha256(String s) {
        try {
            return Base64.getUrlEncoder().withoutPadding().encodeToString(
                    MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.US_ASCII)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
