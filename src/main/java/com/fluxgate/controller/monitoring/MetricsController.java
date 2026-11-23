package com.fluxgate.controller.monitoring;

import com.fluxgate.model.BackendServer;
import com.fluxgate.service.BackendRegistry;
import com.fluxgate.service.HealthCheckService;
import com.fluxgate.service.RateLimiterService;
import com.fluxgate.service.RequestCoalescingService;
import com.fluxgate.service.TrafficMetricsService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Telemetry and operational endpoints: traffic metrics, on-demand health checks,
 * and SingleFlight request-coalescing configuration.
 */
@RestController
@RequestMapping("/fluxgate")
public class MetricsController {

    private final BackendRegistry backendRegistry;
    private final HealthCheckService healthCheckService;
    private final RateLimiterService rateLimiterService;
    private final RequestCoalescingService requestCoalescingService;
    private final TrafficMetricsService trafficMetricsService;

    public MetricsController(BackendRegistry backendRegistry,
                             HealthCheckService healthCheckService,
                             RateLimiterService rateLimiterService,
                             RequestCoalescingService requestCoalescingService,
                             TrafficMetricsService trafficMetricsService) {
        this.backendRegistry = backendRegistry;
        this.healthCheckService = healthCheckService;
        this.rateLimiterService = rateLimiterService;
        this.requestCoalescingService = requestCoalescingService;
        this.trafficMetricsService = trafficMetricsService;
    }

    /**
     * Retrieves live ingress traffic metrics and recent request transactions.
     */
    @GetMapping("/metrics")
    public ResponseEntity<Map<String, Object>> getMetrics() {
        return ResponseEntity.ok(Map.of(
                "totalRequests", trafficMetricsService.getTotalRequests(),
                "averageLatencyMs", trafficMetricsService.getAverageLatencyMs(),
                "status2xx", trafficMetricsService.getTotal2xx(),
                "status4xx", trafficMetricsService.getTotal4xx(),
                "status5xx", trafficMetricsService.getTotal5xx(),
                "totalBlockedRequests", rateLimiterService.getTotalBlockedRequests(),
                "cacheHits", trafficMetricsService.getTotalCacheHits(),
                "recentRequests", trafficMetricsService.getRecentRequests()
        ));
    }

    /**
     * Resets traffic metrics buffer and counters.
     */
    @DeleteMapping("/metrics")
    public ResponseEntity<Map<String, Object>> resetMetrics() {
        trafficMetricsService.reset();
        return ResponseEntity.ok(Map.of("message", "Traffic metrics and logs reset successfully"));
    }

    /**
     * Triggers an immediate health check across all registered backends.
     */
    @PostMapping("/health-check")
    public ResponseEntity<Map<String, Object>> triggerHealthCheck() {
        healthCheckService.runPeriodicHealthChecks();
        return ResponseEntity.ok(Map.of(
                "message", "Health check completed",
                "healthyCount", backendRegistry.getHealthyBackends().size(),
                "totalCount", backendRegistry.getAllBackends().size()
        ));
    }

    /**
     * Returns SingleFlight request coalescing telemetry and efficiency statistics.
     */
    @GetMapping("/coalescing")
    public ResponseEntity<Map<String, Object>> getCoalescingStats() {
        return ResponseEntity.ok(requestCoalescingService.getStats());
    }

    /**
     * Dynamically updates SingleFlight request coalescing settings.
     */
    @PostMapping("/coalescing")
    public ResponseEntity<Map<String, Object>> updateCoalescingConfig(
            @RequestParam(required = false) Boolean enabled,
            @RequestParam(required = false) Long timeoutMs) {

        if (enabled != null) {
            requestCoalescingService.setEnabled(enabled);
        }
        if (timeoutMs != null) {
            requestCoalescingService.setTimeoutMs(timeoutMs);
        }

        Map<String, Object> res = new HashMap<>(requestCoalescingService.getStats());
        res.put("message", "Request coalescing configuration updated successfully");
        return ResponseEntity.ok(res);
    }
}
