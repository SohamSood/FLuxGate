package com.fluxgate.controller.strategy;

import com.fluxgate.strategy.LoadBalancingStrategyManager;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/**
 * Administrative endpoints for dynamic load-balancing strategy control.
 * Retrieve the active strategy, list available strategies, or switch at runtime.
 */
@RestController
@RequestMapping("/fluxgate/strategy")
public class StrategyController {

    private final LoadBalancingStrategyManager strategyManager;

    public StrategyController(LoadBalancingStrategyManager strategyManager) {
        this.strategyManager = strategyManager;
    }

    /**
     * Retrieves current and available load balancing strategies.
     */
    @GetMapping
    public ResponseEntity<Map<String, Object>> getStrategy() {
        return ResponseEntity.ok(Map.of(
                "active", strategyManager.getActiveStrategyName(),
                "available", strategyManager.getAvailableStrategies()
        ));
    }

    /**
     * Updates active load balancing strategy dynamically at runtime.
     */
    @PostMapping
    public ResponseEntity<Map<String, Object>> setStrategy(@RequestParam String name) {
        try {
            strategyManager.setActiveStrategy(name);
            return ResponseEntity.ok(Map.of(
                    "message", "Load balancing strategy updated successfully",
                    "active", strategyManager.getActiveStrategyName()
            ));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
    }
}
