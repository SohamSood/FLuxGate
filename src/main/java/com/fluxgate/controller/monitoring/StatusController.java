package com.fluxgate.controller.monitoring;

import com.fluxgate.model.BackendServer;
import com.fluxgate.resilience.CircuitBreakerManager;
import com.fluxgate.service.BackendRegistry;
import com.fluxgate.service.IpAccessControlService;
import com.fluxgate.service.RequestCoalescingService;
import com.fluxgate.service.ResponseCacheService;
import com.fluxgate.service.RateLimiterService;
import com.fluxgate.service.TrafficMetricsService;
import com.fluxgate.strategy.LoadBalancingStrategyManager;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Aggregated cluster and telemetry status endpoint.
 * Combines backend, strategy, rate-limiter, cache, coalescing, circuit-breaker,
 * IP-filter, and metrics telemetry into a single response.
 */
@RestController
@RequestMapping("/fluxgate/status")
public class StatusController {

    private final BackendRegistry backendRegistry;
    private final LoadBalancingStrategyManager strategyManager;
    private final RateLimiterService rateLimiterService;
    private final ResponseCacheService responseCacheService;
    private final RequestCoalescingService requestCoalescingService;
    private final CircuitBreakerManager circuitBreakerManager;
    private final IpAccessControlService ipAccessControlService;
    private final TrafficMetricsService trafficMetricsService;

    public StatusController(BackendRegistry backendRegistry,
                            LoadBalancingStrategyManager strategyManager,
                            RateLimiterService rateLimiterService,
                            ResponseCacheService responseCacheService,
                            RequestCoalescingService requestCoalescingService,
                            CircuitBreakerManager circuitBreakerManager,
                            IpAccessControlService ipAccessControlService,
                            TrafficMetricsService trafficMetricsService) {
        this.backendRegistry = backendRegistry;
        this.strategyManager = strategyManager;
        this.rateLimiterService = rateLimiterService;
        this.responseCacheService = responseCacheService;
        this.requestCoalescingService = requestCoalescingService;
        this.circuitBreakerManager = circuitBreakerManager;
        this.ipAccessControlService = ipAccessControlService;
        this.trafficMetricsService = trafficMetricsService;
    }

    /**
     * Returns full status information for all registered backend instances and subsystems.
     */
    @GetMapping
    public ResponseEntity<Map<String, Object>> getStatus() {
        List<BackendServer> all = backendRegistry.getAllBackends();
        List<BackendServer> healthy = backendRegistry.getHealthyBackends();

        Map<String, Object> response = new HashMap<>();
        response.put("service", "FluxGate Reverse Proxy & Load Balancer");
        response.put("strategy", strategyManager.getActiveStrategyName());
        response.put("availableStrategies", strategyManager.getAvailableStrategies());
        response.put("healthyCount", healthy.size());
        response.put("totalCount", all.size());
        response.put("backends", all);
        response.put("rateLimiter", Map.of(
                "enabled", rateLimiterService.isEnabled(),
                "capacity", rateLimiterService.getCapacity(),
                "refillRatePerMinute", rateLimiterService.getRefillRatePerMinute(),
                "blockedRequests", rateLimiterService.getTotalBlockedRequests()
        ));
        response.put("cache", responseCacheService.getStats());
        response.put("coalescing", requestCoalescingService.getStats());
        response.put("circuitBreakers", circuitBreakerManager.getTelemetry());
        response.put("ipFilter", Map.of(
                "enabled", ipAccessControlService.isEnabled(),
                "blockedIps", ipAccessControlService.getBlockedIps()
        ));
        response.put("metrics", Map.of(
                "totalRequests", trafficMetricsService.getTotalRequests(),
                "averageLatencyMs", trafficMetricsService.getAverageLatencyMs(),
                "status2xx", trafficMetricsService.getTotal2xx(),
                "status4xx", trafficMetricsService.getTotal4xx(),
                "status5xx", trafficMetricsService.getTotal5xx(),
                "cacheHits", trafficMetricsService.getTotalCacheHits(),
                "coalescedRequests", trafficMetricsService.getTotalCoalesced()
        ));

        return ResponseEntity.ok(response);
    }
}
