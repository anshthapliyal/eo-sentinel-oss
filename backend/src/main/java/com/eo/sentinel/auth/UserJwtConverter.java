package com.eo.sentinel.auth;

import java.util.List;
import java.util.UUID;
import org.springframework.core.convert.converter.Converter;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

/**
 * Turns a verified JWT into an authentication, after checking the user still exists, is enabled and
 * the token version matches. A user who must change their password only gets the
 * PASSWORD_CHANGE_REQUIRED authority, which opens just the change-password and "me" endpoints.
 */
public class UserJwtConverter implements Converter<Jwt, AbstractAuthenticationToken> {

    public static final String PASSWORD_CHANGE_REQUIRED = "PASSWORD_CHANGE_REQUIRED";

    private final UserStore users;

    public UserJwtConverter(UserStore users) {
        this.users = users;
    }

    @Override
    public AbstractAuthenticationToken convert(Jwt jwt) {
        UUID id;
        try {
            id = UUID.fromString(jwt.getSubject());
        } catch (RuntimeException e) {
            throw new InvalidBearerTokenException("Invalid subject");
        }
        Number tv = jwt.getClaim("tv");
        UserAccount user = users.findByIdCached(id)
                .filter(UserAccount::enabled)
                .filter(u -> tv != null && u.tokenVersion() == tv.intValue())
                .orElseThrow(() -> new InvalidBearerTokenException("Token revoked"));
        var authority = user.mustChangePassword()
                ? new SimpleGrantedAuthority(PASSWORD_CHANGE_REQUIRED)
                : new SimpleGrantedAuthority("ROLE_" + user.role());
        return new JwtAuthenticationToken(jwt, List.of(authority), user.email());
    }
}
