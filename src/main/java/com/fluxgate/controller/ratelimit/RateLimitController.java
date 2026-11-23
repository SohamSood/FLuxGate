package com.fluxgate.controller.ratelimit;

import com.fluxgate.service.RateLimiterService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.HashMap;
import java.util.Map;

/**
 * Administrative endpoints for the adaptive per-IP token-bucket rate limiter.
 * Inspect and tune burst capacity and refill rate at runtime.
 */
@RestController
@RequestMapping("/fluxgate/rate-limit")
public class RateLimitController {

    private final RateLimiterService rateLimiterService;

    public RateLimitController(RateLimiterService rateLimiterService) {
        this.rateLimiterService = rateLimiterService;
    }

    /**
     * Retrieves rate limiter configuration and telemetry.
     */
    @GetMapping
    public ResponseEntity<Map<String, Object>> getRateLimit() {
        return ResponseEntity.ok(Map.of(
                "enabled", rateLimiterService.isEnabled(),
                "capacity", rateLimiterService.getCapacity(),
                "refillRatePerMinute", rateLimiterService.getRefillRatePerMinute(),
                "totalAllowedRequests", rateLimiterService.getTotalAllowedRequests(),
                "totalBlockedRequests", rateLimiterService.getTotalBlockedRequests(),
                "trackedIpCount", rateLimiterService.getTrackedIpCount()
        ));
    }

    /**
     * Updates rate limiter configuration dynamically at runtime.
     */
    @PostMapping
    public ResponseEntity<Map<String, Object>> updateRateLimit(
            @RequestParam(required = false) Boolean enabled,
            @RequestParam(required = false) Integer capacity,
            @RequestParam(required = false) Integer refillRatePerMinute) {

        if (enabled != null) {
            rateLimiterService.setEnabled(enabled);
        }
        if (capacity != null) {
            rateLimiterService.setCapacity(capacity);
        }
        if (refillRatePerMinute != null) {
            rateLimiterService.setRefillRatePerMinute(refillRatePerMinute);
        }

        return ResponseEntity.ok(Map.of(
                "message", "Rate limiter configuration updated successfully",
                "enabled", rateLimiterService.isEnabled(),
                "capacity", rateLimiterService.getCapacity(),
                "refillRatePerMinute", rateLimiterService.getRefillRatePerMinute()
        ));
    }
}
