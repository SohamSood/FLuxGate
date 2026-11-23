package com.fluxgate.controller.monitoring;

import com.fluxgate.resilience.CircuitBreakerManager;
import com.fluxgate.service.GatewayStatusService;
import com.fluxgate.service.IpAccessControlService;
import com.fluxgate.service.RequestCoalescingService;
import com.fluxgate.service.ResponseCacheService;
import com.fluxgate.service.RateLimiterService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.HashMap;
import java.util.Map;

/**
 * Self-health check endpoint used by container orchestrators (Render / K8s / ECS).
 * Intentionally unauthenticated so probes can scrape it without credentials.
 */
@RestController
@RequestMapping("/fluxgate/health")
public class HealthController {

    private final GatewayStatusService gatewayStatusService;
    private final RateLimiterService rateLimiterService;
    private final ResponseCacheService responseCacheService;
    private final RequestCoalescingService requestCoalescingService;
    private final CircuitBreakerManager circuitBreakerManager;
    private final IpAccessControlService ipAccessControlService;

    public HealthController(GatewayStatusService gatewayStatusService,
                            RateLimiterService rateLimiterService,
                            ResponseCacheService responseCacheService,
                            RequestCoalescingService requestCoalescingService,
                            CircuitBreakerManager circuitBreakerManager,
                            IpAccessControlService ipAccessControlService) {
        this.gatewayStatusService = gatewayStatusService;
        this.rateLimiterService = rateLimiterService;
        this.responseCacheService = responseCacheService;
        this.requestCoalescingService = requestCoalescingService;
        this.circuitBreakerManager = circuitBreakerManager;
        this.ipAccessControlService = ipAccessControlService;
    }

    /**
     * Returns system UP status and subsystem indicators.
     */
    @GetMapping
    public ResponseEntity<Map<String, Object>> getHealth() {
        Map<String, Object> summary = gatewayStatusService.getBackendSummary();
        Map<String, Object> response = new HashMap<>();
        response.putAll(summary);
        response.put("status", "UP");
        response.put("service", "FluxGate");
        response.put("rateLimiterEnabled", rateLimiterService.isEnabled());
        response.put("edgeCacheEnabled", responseCacheService.isEnabled());
        response.put("coalescingEnabled", requestCoalescingService.isEnabled());
        response.put("upstreamCallsSaved", requestCoalescingService.getUpstreamCallsSaved());
        response.put("circuitBreakersOpen", circuitBreakerManager.getTelemetry().get("openCircuits"));
        response.put("circuitBreakerEnabled", circuitBreakerManager.isEnabled());
        response.put("ipFilterEnabled", ipAccessControlService.isEnabled());
        response.put("blockedIpsCount", ipAccessControlService.getBlockedIps().size());

        return ResponseEntity.ok(response);
    }
}
