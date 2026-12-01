package com.fluxgate.service;

import com.fluxgate.config.FluxGateProperties;
import com.fluxgate.model.BackendServer;
import com.fluxgate.resilience.CircuitBreakerManager;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Enterprise Cookie-based Session Affinity (Sticky Sessions).
 * Pins a client session to a specific healthy backend instance,
 * falling back transparently to the load balancer if the pinned node becomes unhealthy or drains.
 */
@Service
public class SessionAffinityService {

    private static final Logger log = LoggerFactory.getLogger(SessionAffinityService.class);

    private final BackendRegistry backendRegistry;
    private final CircuitBreakerManager circuitBreakerManager;
    private final AtomicBoolean enabled;
    private final String cookieName;
    private final int maxAgeSeconds;

    public SessionAffinityService(BackendRegistry backendRegistry,
                                  CircuitBreakerManager circuitBreakerManager,
                                  FluxGateProperties properties) {
        this.backendRegistry = backendRegistry;
        this.circuitBreakerManager = circuitBreakerManager;
        var aff = properties.getAffinity();
        this.enabled = new AtomicBoolean(aff != null && aff.isEnabled());
        this.cookieName = (aff != null && aff.getCookieName() != null) ? aff.getCookieName() : "FLUXGATE_AFFINITY";
        this.maxAgeSeconds = (aff != null) ? aff.getMaxAgeSeconds() : 86400;
        log.info("[AFFINITY] Initialized Session Affinity: enabled={}, cookieName={}", enabled.get(), cookieName);
    }

    public boolean isEnabled() {
        return enabled.get();
    }

    public void setEnabled(boolean enabled) {
        this.enabled.set(enabled);
        log.info("[AFFINITY] State dynamically changed to: {}", enabled);
    }

    public String getCookieName() {
        return cookieName;
    }

    public int getMaxAgeSeconds() {
        return maxAgeSeconds;
    }

    /**
     * Resolves the pinned backend from the request cookie (or X-FluxGate-Affinity header)
     * if valid, healthy, not draining, and permitted by circuit breaker.
     */
    public Optional<BackendServer> resolvePinnedBackend(HttpServletRequest request) {
        if (!enabled.get() || request == null) {
            return Optional.empty();
        }

        String targetUrl = null;
        if (request.getCookies() != null) {
            for (Cookie cookie : request.getCookies()) {
                if (cookieName.equalsIgnoreCase(cookie.getName())) {
                    targetUrl = decodeBackendUrl(cookie.getValue());
                    break;
                }
            }
        }

        if (targetUrl == null || targetUrl.isBlank()) {
            String headerVal = request.getHeader("X-FluxGate-Affinity");
            if (headerVal != null && !headerVal.isBlank()) {
                targetUrl = decodeBackendUrl(headerVal.trim());
            }
        }

        if (targetUrl == null || targetUrl.isBlank()) {
            return Optional.empty();
        }

        Optional<BackendServer> backendOpt = backendRegistry.findByUrl(targetUrl);
        if (backendOpt.isPresent()) {
            BackendServer backend = backendOpt.get();
            // Pinned backend must be healthy, not draining, and circuit breaker must permit traffic
            if (backend.isHealthy() && !backend.isDraining() && circuitBreakerManager.isRequestPermitted(backend.getUrl())) {
                log.debug("[AFFINITY HIT] Pinned session routed directly to backend {}", backend.getUrl());
                return Optional.of(backend);
            } else {
                log.info("[AFFINITY FALLBACK] Pinned backend {} is unavailable (healthy={}, draining={}). Falling back to load balancer.",
                        backend.getUrl(), backend.isHealthy(), backend.isDraining());
            }
        }

        return Optional.empty();
    }

    /**
     * Generates a Set-Cookie header string to pin subsequent client requests to the given backend.
     */
    public String createAffinityCookie(String backendUrl) {
        return createAffinityCookie(backendUrl, false);
    }

    /**
     * Generates a Set-Cookie header string with optional Secure attribute when served over HTTPS.
     */
    public String createAffinityCookie(String backendUrl, boolean secure) {
        String encoded = encodeBackendUrl(backendUrl);
        return String.format("%s=%s; Path=/; Max-Age=%d; HttpOnly; SameSite=Lax%s",
                cookieName, encoded, maxAgeSeconds, secure ? "; Secure" : "");
    }

    public static String encodeBackendUrl(String url) {
        if (url == null) return "";
        return Base64.getUrlEncoder().withoutPadding().encodeToString(url.getBytes(StandardCharsets.UTF_8));
    }

    public static String decodeBackendUrl(String encoded) {
        if (encoded == null || encoded.isBlank()) return "";
        try {
            return new String(Base64.getUrlDecoder().decode(encoded.trim()), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            // If already plaintext or unpadded, return trimmed string
            return encoded.trim();
        }
    }
}
