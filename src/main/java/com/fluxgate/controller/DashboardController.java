package com.fluxgate.controller;

import com.fluxgate.resilience.CircuitBreakerManager;
import com.fluxgate.service.GatewayStatusService;
import com.fluxgate.service.RateLimiterService;
import com.fluxgate.service.RequestCoalescingService;
import com.fluxgate.service.ResponseCacheService;
import com.fluxgate.service.TrafficMetricsService;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ResponseBody;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Serves the interactive Web Dashboard and API landing page for FluxGate.
 */
@Controller
public class DashboardController {

    private final GatewayStatusService gatewayStatusService;
    private final RateLimiterService rateLimiterService;
    private final ResponseCacheService responseCacheService;
    private final TrafficMetricsService trafficMetricsService;
    private final CircuitBreakerManager circuitBreakerManager;
    private final RequestCoalescingService requestCoalescingService;

    public DashboardController(GatewayStatusService gatewayStatusService,
                               RateLimiterService rateLimiterService,
                               ResponseCacheService responseCacheService,
                               TrafficMetricsService trafficMetricsService,
                               CircuitBreakerManager circuitBreakerManager,
                               RequestCoalescingService requestCoalescingService) {
        this.gatewayStatusService = gatewayStatusService;
        this.rateLimiterService = rateLimiterService;
        this.responseCacheService = responseCacheService;
        this.trafficMetricsService = trafficMetricsService;
        this.circuitBreakerManager = circuitBreakerManager;
        this.requestCoalescingService = requestCoalescingService;
    }

    @GetMapping(value = {"/", "/dashboard"}, produces = MediaType.TEXT_HTML_VALUE)
    @ResponseBody
    public String getDashboardHtml() {
        return DASHBOARD_HTML;
    }

    @GetMapping(value = "/", produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseBody
    public ResponseEntity<Map<String, Object>> getLandingJson() {
        Map<String, Object> summary = gatewayStatusService.getBackendSummary();
        Map<String, Object> response = new HashMap<>();
        response.putAll(summary);
        response.put("service", "FluxGate Reverse Proxy & Load Balancer");
        response.put("version", "1.4.0");
        response.put("status", ((Number) summary.get("healthyBackends")).intValue() == 0 ? "DEGRADED" : "HEALTHY");
        response.put("rateLimiterEnabled", rateLimiterService.isEnabled());
        response.put("edgeCacheEnabled", responseCacheService.isEnabled());
        response.put("coalescingEnabled", requestCoalescingService.isEnabled());
        response.put("coalescing", requestCoalescingService.getStats());
        response.put("circuitBreakers", circuitBreakerManager.getTelemetry());
        response.put("dashboardUrl", "/dashboard");
        response.put("testEndpoint", "/hello");
        response.put("managementEndpoints", Map.of(
                "health", "/fluxgate/health",
                "status", "/fluxgate/status",
                "circuitBreakers", "/fluxgate/circuit-breakers",
                "strategy", "/fluxgate/strategy",
                "rateLimit", "/fluxgate/rate-limit",
                "cache", "/fluxgate/cache",
                "coalescing", "/fluxgate/coalescing",
                "metrics", "/fluxgate/metrics",
                "backends", "/fluxgate/backends",
                "healthCheck", "/fluxgate/health-check"
        ));

        return ResponseEntity.ok(response);
    }

    /**
     * Dashboard HTML loaded from the static classpath resource
     * ({@code static/dashboard.html}) so presentation is separated from Java source.
     */
    public static final String DASHBOARD_HTML;

    static {
        try (InputStream is = DashboardController.class.getResourceAsStream("/static/dashboard.html")) {
            if (is == null) {
                throw new IllegalStateException("static/dashboard.html not found on classpath");
            }
            DASHBOARD_HTML = new String(is.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new ExceptionInInitializerError(e);
        }
    }
}
