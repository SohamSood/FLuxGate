package com.fluxgate.controller.resilience;

import com.fluxgate.resilience.CircuitBreakerManager;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/**
 * Administrative endpoints for the dynamic circuit breaker.
 * Inspect breaker state, trip or reset circuits for chaos drills, and toggle enforcement.
 */
@RestController
@RequestMapping("/fluxgate/circuit-breakers")
public class CircuitBreakerController {

    private final CircuitBreakerManager circuitBreakerManager;

    public CircuitBreakerController(CircuitBreakerManager circuitBreakerManager) {
        this.circuitBreakerManager = circuitBreakerManager;
    }

    /**
     * Returns full circuit breaker telemetry for all backends.
     */
    @GetMapping
    public ResponseEntity<Map<String, Object>> getCircuitBreakers() {
        return ResponseEntity.ok(circuitBreakerManager.getTelemetry());
    }

    /**
     * Resets a specific backend circuit breaker or all circuit breakers to CLOSED.
     */
    @PostMapping("/reset")
    public ResponseEntity<Map<String, Object>> resetCircuitBreakers(@RequestBody(required = false) Map<String, String> body) {
        String url = (body != null) ? body.get("url") : null;
        if (url != null && !url.isBlank()) {
            circuitBreakerManager.reset(url);
            return ResponseEntity.ok(Map.of(
                    "message", "Circuit breaker for backend reset to CLOSED",
                    "backendUrl", url,
                    "telemetry", circuitBreakerManager.getCircuitBreaker(url).getTelemetry()
            ));
        } else {
            circuitBreakerManager.resetAll();
            return ResponseEntity.ok(Map.of(
                    "message", "All circuit breakers reset to CLOSED",
                    "telemetry", circuitBreakerManager.getTelemetry()
            ));
        }
    }

    /**
     * Manually trips a backend circuit breaker to OPEN for chaos drill / resilience testing.
     */
    @PostMapping("/trip")
    public ResponseEntity<Map<String, Object>> tripCircuitBreaker(@RequestBody Map<String, String> body) {
        String url = body.get("url");
        String reason = body.getOrDefault("reason", "Manual chaos simulation drill");
        if (url == null || url.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("error", "Field 'url' is required"));
        }
        circuitBreakerManager.trip(url, reason);
        return ResponseEntity.ok(Map.of(
                "message", "Circuit breaker manually tripped to OPEN",
                "backendUrl", url,
                "reason", reason,
                "telemetry", circuitBreakerManager.getCircuitBreaker(url).getTelemetry()
        ));
    }

    /**
     * Enables or disables circuit breaker enforcement.
     */
    @PostMapping("/toggle")
    public ResponseEntity<Map<String, Object>> toggleCircuitBreaker(@RequestBody(required = false) Map<String, Boolean> body) {
        boolean newState = (body != null && body.containsKey("enabled"))
                ? body.get("enabled")
                : !circuitBreakerManager.isEnabled();

        circuitBreakerManager.setEnabled(newState);
        return ResponseEntity.ok(Map.of(
                "message", "Circuit breaker enabled status updated",
                "enabled", circuitBreakerManager.isEnabled()
        ));
    }
}
