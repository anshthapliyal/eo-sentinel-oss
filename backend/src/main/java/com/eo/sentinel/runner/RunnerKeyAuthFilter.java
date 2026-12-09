package com.eo.sentinel.runner;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

/** Authenticates {@code Authorization: Runner <key>} for /api/runner/**. Not a Spring bean on purpose. */
public class RunnerKeyAuthFilter extends OncePerRequestFilter {

    private static final String PREFIX = "Runner ";

    /** Authentication whose principal is the {@link RunnerPrincipal}. */
    static final class RunnerAuthentication extends AbstractAuthenticationToken {
        private final RunnerPrincipal principal;

        RunnerAuthentication(RunnerPrincipal principal) {
            super(List.of(new SimpleGrantedAuthority("RUNNER")));
            this.principal = principal;
            setAuthenticated(true);
        }

        @Override
        public Object getCredentials() {
            return "";
        }

        @Override
        public Object getPrincipal() {
            return principal;
        }

        @Override
        public String getName() {
            return principal.name();
        }
    }

    private final RunnerStore runners;

    public RunnerKeyAuthFilter(RunnerStore runners) {
        this.runners = runners;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String header = request.getHeader("Authorization");
        if (header != null && header.startsWith(PREFIX) && header.length() > PREFIX.length() + 8) {
            runners.authenticate(header.substring(PREFIX.length()).trim()).ifPresent(principal ->
                    SecurityContextHolder.getContext().setAuthentication(new RunnerAuthentication(principal)));
        }
        chain.doFilter(request, response);
    }
}
