package com.fluxgate.service;

import com.fluxgate.config.FluxGateProperties;
import com.fluxgate.model.BackendServer;
import com.fluxgate.resilience.CircuitBreakerManager;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

class SessionAffinityServiceTest {

    private BackendRegistry backendRegistry;
    private CircuitBreakerManager circuitBreakerManager;
    private FluxGateProperties properties;
    private SessionAffinityService affinityService;

    @BeforeEach
    void setUp() {
        properties = new FluxGateProperties();
        properties.getAffinity().setEnabled(true);
        properties.getAffinity().setCookieName("FLUXGATE_AFFINITY");

        backendRegistry = new BackendRegistry(properties);
        circuitBreakerManager = new CircuitBreakerManager(properties);

        backendRegistry.registerBackend("http://backend-1:8081");
        backendRegistry.registerBackend("http://backend-2:8082");

        affinityService = new SessionAffinityService(backendRegistry, circuitBreakerManager, properties);
    }

    @Test
    @DisplayName("Should encode and decode backend URL consistently")
    void testUrlEncodingDecoding() {
        String url = "http://backend-1:8081";
        String encoded = SessionAffinityService.encodeBackendUrl(url);
        assertNotNull(encoded);
        assertFalse(encoded.contains("/"));

        String decoded = SessionAffinityService.decodeBackendUrl(encoded);
        assertEquals(url, decoded);
    }

    @Test
    @DisplayName("Should generate proper Set-Cookie header string")
    void testCreateAffinityCookie() {
        String cookieHeader = affinityService.createAffinityCookie("http://backend-1:8081");
        assertTrue(cookieHeader.startsWith("FLUXGATE_AFFINITY="));
        assertTrue(cookieHeader.contains("Path=/"));
        assertTrue(cookieHeader.contains("HttpOnly"));
        assertTrue(cookieHeader.contains("SameSite=Lax"));
    }

    @Test
    @DisplayName("Should resolve pinned backend from FLUXGATE_AFFINITY cookie")
    void testResolvePinnedBackendFromCookie() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        String encoded = SessionAffinityService.encodeBackendUrl("http://backend-2:8082");
        request.setCookies(new Cookie("FLUXGATE_AFFINITY", encoded));

        Optional<BackendServer> resolved = affinityService.resolvePinnedBackend(request);
        assertTrue(resolved.isPresent());
        assertEquals("http://backend-2:8082", resolved.get().getUrl());
    }

    @Test
    @DisplayName("Should resolve pinned backend from X-FluxGate-Affinity header")
    void testResolvePinnedBackendFromHeader() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        String encoded = SessionAffinityService.encodeBackendUrl("http://backend-1:8081");
        request.addHeader("X-FluxGate-Affinity", encoded);

        Optional<BackendServer> resolved = affinityService.resolvePinnedBackend(request);
        assertTrue(resolved.isPresent());
        assertEquals("http://backend-1:8081", resolved.get().getUrl());
    }

    @Test
    @DisplayName("Should fallback (return empty) when pinned backend is unhealthy")
    void testFallbackWhenPinnedBackendUnhealthy() {
        BackendServer b1 = backendRegistry.findByUrl("http://backend-1:8081").orElseThrow();
        b1.markUnhealthy("Down for testing");

        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setCookies(new Cookie("FLUXGATE_AFFINITY", SessionAffinityService.encodeBackendUrl("http://backend-1:8081")));

        Optional<BackendServer> resolved = affinityService.resolvePinnedBackend(request);
        assertTrue(resolved.isEmpty(), "Should not route to unhealthy backend despite sticky cookie");
    }

    @Test
    @DisplayName("Should fallback (return empty) when pinned backend is draining")
    void testFallbackWhenPinnedBackendDraining() {
        backendRegistry.setBackendDraining("http://backend-1:8081", true);

        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setCookies(new Cookie("FLUXGATE_AFFINITY", SessionAffinityService.encodeBackendUrl("http://backend-1:8081")));

        Optional<BackendServer> resolved = affinityService.resolvePinnedBackend(request);
        assertTrue(resolved.isEmpty(), "Should not route to draining backend despite sticky cookie");
    }

    @Test
    @DisplayName("Should fallback (return empty) when pinned backend circuit breaker is OPEN")
    void testFallbackWhenCircuitBreakerOpen() {
        circuitBreakerManager.trip("http://backend-1:8081", "Chaos drill");

        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setCookies(new Cookie("FLUXGATE_AFFINITY", SessionAffinityService.encodeBackendUrl("http://backend-1:8081")));

        Optional<BackendServer> resolved = affinityService.resolvePinnedBackend(request);
        assertTrue(resolved.isEmpty(), "Should not route to tripped circuit backend despite sticky cookie");
    }

    @Test
    @DisplayName("Should ignore cookie and return empty when affinity is disabled")
    void testDisabledAffinity() {
        affinityService.setEnabled(false);

        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setCookies(new Cookie("FLUXGATE_AFFINITY", SessionAffinityService.encodeBackendUrl("http://backend-1:8081")));

        Optional<BackendServer> resolved = affinityService.resolvePinnedBackend(request);
        assertTrue(resolved.isEmpty());
    }
}
