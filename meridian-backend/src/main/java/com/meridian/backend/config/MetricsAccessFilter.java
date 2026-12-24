package com.meridian.backend.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * Guards the Prometheus endpoint with a shared token.
 *
 * <p>A scrape says how many orders went through in the last minute, how long they took and when the
 * service restarted. That is not catastrophic to leak, but it is nobody's business but the
 * operator's, and it is the kind of thing that quietly ends up indexed. So the endpoint answers 404
 * — not 401, which would confirm it is there — unless the request carries the token, and it is off
 * entirely until a token is set.
 *
 * <p>Health stays open: the Docker healthcheck and the uptime monitor need it, and it says nothing.
 */
@Component
public class MetricsAccessFilter extends OncePerRequestFilter {

    public static final String HEADER = "X-Metrics-Token";
    private static final String PROMETHEUS = "/actuator/prometheus";

    private final byte[] token;

    public MetricsAccessFilter(@Value("${metrics.token:}") String token) {
        this.token = token == null ? new byte[0] : token.trim().getBytes(StandardCharsets.UTF_8);
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !request.getRequestURI().startsWith(PROMETHEUS);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (token.length == 0 || !matches(request.getHeader(HEADER))) {
            response.setStatus(HttpServletResponse.SC_NOT_FOUND);
            return;
        }
        chain.doFilter(request, response);
    }

    /** Constant-time, so the endpoint cannot be found a character at a time. */
    private boolean matches(String offered) {
        if (offered == null) {
            return false;
        }
        return MessageDigest.isEqual(token, offered.trim().getBytes(StandardCharsets.UTF_8));
    }
}
