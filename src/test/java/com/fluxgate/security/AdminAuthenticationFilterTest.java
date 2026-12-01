package com.fluxgate.security;

import com.fluxgate.config.FluxGateProperties;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.junit.jupiter.api.Assertions.*;

class AdminAuthenticationFilterTest {

    private static final String ADMIN_TOKEN = "secret-token-xyz";
    private FluxGateProperties properties;
    private AdminAuthenticationFilter filter;

    @BeforeEach
    void setUp() {
        properties = new FluxGateProperties();
        properties.getSecurity().setAdminToken(ADMIN_TOKEN);
        filter = new AdminAuthenticationFilter(properties);
    }

    @Test
    @DisplayName("Should allow requests with valid X-Admin-Token")
    void testValidToken() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/fluxgate/circuit-breakers/trip");
        request.addHeader("X-Admin-Token", ADMIN_TOKEN);
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        filter.doFilterInternal(request, response, chain);

        assertEquals(200, response.getStatus());
    }

    @Test
    @DisplayName("Should reject requests missing token with 401 Unauthorized")
    void testMissingToken() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/fluxgate/circuit-breakers/trip");
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        filter.doFilterInternal(request, response, chain);

        assertEquals(401, response.getStatus());
        assertTrue(response.getContentAsString().contains("Unauthorized"));
    }

    @Test
    @DisplayName("Should exempt health probe from authentication")
    void testHealthProbeExempt() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/fluxgate/health");
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        filter.doFilterInternal(request, response, chain);

        assertEquals(200, response.getStatus());
    }

    @Test
    @DisplayName("Should lock out IP with 429 after 10 consecutive failed attempts")
    void testBruteForceLockout() throws Exception {
        String attackerIp = "198.51.100.55";

        // Perform 10 failed attempts
        for (int i = 0; i < 10; i++) {
            MockHttpServletRequest req = new MockHttpServletRequest("POST", "/fluxgate/strategy");
            req.setRemoteAddr(attackerIp);
            req.addHeader("X-Admin-Token", "wrong-token-" + i);
            MockHttpServletResponse resp = new MockHttpServletResponse();
            filter.doFilterInternal(req, resp, new MockFilterChain());
            assertEquals(401, resp.getStatus());
        }

        // 11th attempt should trigger 429 Too Many Requests
        MockHttpServletRequest lockoutReq = new MockHttpServletRequest("POST", "/fluxgate/strategy");
        lockoutReq.setRemoteAddr(attackerIp);
        lockoutReq.addHeader("X-Admin-Token", "wrong-token-11");
        MockHttpServletResponse lockoutResp = new MockHttpServletResponse();
        filter.doFilterInternal(lockoutReq, lockoutResp, new MockFilterChain());

        assertEquals(429, lockoutResp.getStatus());
        assertTrue(lockoutResp.getContentAsString().contains("Too Many Requests"));
        assertEquals("60", lockoutResp.getHeader("Retry-After"));
    }

    @Test
    @DisplayName("Should fail closed with 401 when adminToken is not configured")
    void testFailClosedWhenTokenUnconfigured() throws Exception {
        FluxGateProperties unconfiguredProps = new FluxGateProperties();
        unconfiguredProps.getSecurity().setAdminToken(null);
        AdminAuthenticationFilter unconfiguredFilter = new AdminAuthenticationFilter(unconfiguredProps);

        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/fluxgate/status");
        MockHttpServletResponse resp = new MockHttpServletResponse();
        unconfiguredFilter.doFilterInternal(req, resp, new MockFilterChain());

        assertEquals(401, resp.getStatus());
        assertTrue(resp.getContentAsString().contains("not configured"));

        // Health probe should still remain accessible
        MockHttpServletRequest healthReq = new MockHttpServletRequest("GET", "/fluxgate/health");
        MockHttpServletResponse healthResp = new MockHttpServletResponse();
        unconfiguredFilter.doFilterInternal(healthReq, healthResp, new MockFilterChain());
        assertEquals(200, healthResp.getStatus());
    }
}
