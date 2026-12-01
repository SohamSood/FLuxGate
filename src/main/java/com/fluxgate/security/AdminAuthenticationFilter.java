package com.fluxgate.security;

import com.fluxgate.config.FluxGateProperties;
import com.fluxgate.util.ProxyHeaderUtils;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

/**
 * Servlet filter that protects FluxGate management endpoints ({@code /fluxgate/*})
 * with a configurable admin authentication token and anti-brute-force lockout.
 *
 * <p>Public reverse-proxy traffic ({@code /}, {@code /dashboard}, {@code /hello}, and the
 * {@code /**} catch-all route) is never subject to this filter's authentication check.
 * Management operations that mutate gateway state (circuit breakers, IP blocks, cache
 * purges, strategy changes, backend registration, rate-limit tuning) require a valid
 * {@code X-Admin-Token} header matching the configured {@code adminToken}.
 *
 * <p>Repeated authentication failures from a single IP trigger a temporary lockout (HTTP 429)
 * to safeguard against brute-force credential stuffing.
 */
@Component
public class AdminAuthenticationFilter extends OncePerRequestFilter {

    private static final String HEALTH_PATH = "/fluxgate/health";
    private static final Set<String> MANAGEMENT_PATH_PREFIXES = Set.of("/fluxgate/");
    private static final int MAX_FAILED_ATTEMPTS = 10;
    private static final long LOCKOUT_DURATION_MS = 60_000L; // 60s lockout window
    private static final int MAX_TRACKED_IPS = 10_000;

    private final String adminToken;
    private final Set<String> trustedProxies;
    private final ConcurrentHashMap<String, FailedAttemptTracker> failedAttempts = new ConcurrentHashMap<>();

    public AdminAuthenticationFilter(FluxGateProperties properties) {
        this.adminToken = properties.getSecurity() != null
                ? properties.getSecurity().getAdminToken()
                : null;
        this.trustedProxies = properties.getSecurity() != null && properties.getSecurity().getTrustedProxies() != null
                ? properties.getSecurity().getTrustedProxies().stream()
                    .map(String::trim)
                    .filter(s -> !s.isEmpty())
                    .collect(Collectors.toSet())
                : Set.of();
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                     HttpServletResponse response,
                                     FilterChain filterChain)
            throws ServletException, IOException {

        String path = request.getRequestURI();

        // Health probe is intentionally exempt so orchestrators (Render/K8s/ECS) can
        // scrape it without credentials. All other management endpoints fail closed.
        if (isManagementPath(path) && !HEALTH_PATH.equals(path)) {
            if (adminToken == null || adminToken.isBlank()) {
                sendUnconfigured(response);
                return;
            }

            String clientIp = ProxyHeaderUtils.extractClientIp(request, trustedProxies);
            evictExpiredTrackersIfNeeded();
            FailedAttemptTracker tracker = failedAttempts.computeIfAbsent(clientIp, k -> new FailedAttemptTracker());

            if (tracker.isLockedOut()) {
                sendLockedOut(response);
                return;
            }

            String providedToken = request.getHeader("X-Admin-Token");
            if (!constantTimeEquals(adminToken, providedToken)) {
                tracker.recordFailure();
                sendUnauthorized(response);
                return;
            } else {
                tracker.reset();
            }
        }

        filterChain.doFilter(request, response);
    }

    private static boolean constantTimeEquals(String expected, String actual) {
        if (expected == null || actual == null) {
            return false;
        }
        return MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                actual.getBytes(StandardCharsets.UTF_8)
        );
    }

    private void evictExpiredTrackersIfNeeded() {
        if (failedAttempts.size() < MAX_TRACKED_IPS) {
            return;
        }
        long now = System.currentTimeMillis();
        failedAttempts.entrySet().removeIf(entry -> entry.getValue().isExpired(now));
        if (failedAttempts.size() >= MAX_TRACKED_IPS) {
            failedAttempts.clear();
        }
    }

    private boolean isManagementPath(String path) {
        if (path == null) {
            return false;
        }
        for (String prefix : MANAGEMENT_PATH_PREFIXES) {
            if (path.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    private void sendUnauthorized(HttpServletResponse response) throws IOException {
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setHeader("X-Proxy-By", "FluxGate-Auth");
        // Never echo the expected or provided token in the response body.
        response.getWriter().write("{\"error\":\"Unauthorized\",\"message\":\"Admin authentication required for management endpoints.\"}");
    }

    private void sendUnconfigured(HttpServletResponse response) throws IOException {
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setHeader("X-Proxy-By", "FluxGate-Auth");
        response.getWriter().write("{\"error\":\"Unauthorized\",\"message\":\"Admin authentication is not configured. Set FLUXGATE_ADMIN_TOKEN to enable management endpoints.\"}");
    }

    private void sendLockedOut(HttpServletResponse response) throws IOException {
        response.setStatus(429); // 429 Too Many Requests
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setHeader("X-Proxy-By", "FluxGate-Auth");
        response.setHeader("Retry-After", "60");
        response.getWriter().write("{\"error\":\"Too Many Requests\",\"message\":\"Too many failed authentication attempts. Access locked for 60 seconds.\"}");
    }

    private static class FailedAttemptTracker {
        private final AtomicInteger count = new AtomicInteger(0);
        private volatile long lockoutUntil = 0L;
        private volatile long windowStartTime = System.currentTimeMillis();

        boolean isLockedOut() {
            return System.currentTimeMillis() < lockoutUntil;
        }

        void recordFailure() {
            long now = System.currentTimeMillis();
            if (now - windowStartTime > LOCKOUT_DURATION_MS) {
                count.set(1);
                windowStartTime = now;
                lockoutUntil = 0L;
            } else if (count.incrementAndGet() >= MAX_FAILED_ATTEMPTS) {
                lockoutUntil = now + LOCKOUT_DURATION_MS;
            }
        }

        void reset() {
            count.set(0);
            lockoutUntil = 0L;
            windowStartTime = System.currentTimeMillis();
        }

        boolean isExpired(long now) {
            return now >= lockoutUntil && (now - windowStartTime) > LOCKOUT_DURATION_MS;
        }
    }
}
