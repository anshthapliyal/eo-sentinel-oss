package com.eo.sentinel.auth;

import com.nimbusds.jose.jwk.source.ImmutableSecret;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;

/**
 * HS256 JWTs for dashboard users. JWT_SECRET must be at least 32 characters. When it is absent a random
 * key is generated for this process (fine for local work and for a single instance, but sessions end on
 * every restart, so set JWT_SECRET wherever it is hosted).
 */
@Configuration
public class JwtSupport {

    public static final Duration TOKEN_LIFETIME = Duration.ofHours(8);
    private static final Logger log = LoggerFactory.getLogger(JwtSupport.class);

    private final SecretKey key;
    private final JwtEncoder encoder;

    public JwtSupport(@Value("${eo.jwt.secret:}") String secret) {
        byte[] bytes;
        if (secret == null || secret.isBlank()) {
            bytes = new byte[32];
            new SecureRandom().nextBytes(bytes);
            log.warn("JWT_SECRET is not set: using a random key, sessions will not survive a restart");
        } else {
            bytes = secret.getBytes(StandardCharsets.UTF_8);
            if (bytes.length < 32) {
                throw new IllegalStateException("JWT_SECRET must be at least 32 characters");
            }
        }
        this.key = new SecretKeySpec(bytes, "HmacSHA256");
        this.encoder = new NimbusJwtEncoder(new ImmutableSecret<>(key));
    }

    @Bean
    public JwtDecoder jwtDecoder() {
        return NimbusJwtDecoder.withSecretKey(key).macAlgorithm(MacAlgorithm.HS256).build();
    }

    public record IssuedToken(String token, Instant expiresAt) {
    }

    /** @param sso how the person signed in; sessions of one kind end when the site switches to the other */
    public IssuedToken issue(UserAccount user, boolean sso) {
        Instant now = Instant.now();
        Instant exp = now.plus(TOKEN_LIFETIME);
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer("eo-sentinel").subject(user.id().toString())
                .issuedAt(now).expiresAt(exp)
                .claim("role", user.role()).claim("tv", user.tokenVersion()).claim("sso", sso)
                .build();
        String token = encoder.encode(JwtEncoderParameters.from(
                JwsHeader.with(MacAlgorithm.HS256).build(), claims)).getTokenValue();
        return new IssuedToken(token, exp);
    }

    /** Signs short-lived values that are not a session: there is no subject, so it never works as a login token. */
    String sign(Map<String, String> values, Duration lifetime) {
        Instant now = Instant.now();
        JwtClaimsSet claims = JwtClaimsSet.builder().issuer("eo-sentinel").issuedAt(now).expiresAt(now.plus(lifetime))
                .claims(c -> c.putAll(values)).build();
        return encoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims))
                .getTokenValue();
    }
}
