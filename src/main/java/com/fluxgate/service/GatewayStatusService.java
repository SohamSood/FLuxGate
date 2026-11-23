package com.fluxgate.service;

import com.fluxgate.model.BackendServer;
import com.fluxgate.strategy.LoadBalancingStrategyManager;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;

/**
 * Shared source of truth for gateway-level status summary (healthy/total backend counts
 * and active load-balancing strategy). Used by both the dashboard landing JSON and the
 * health endpoint to avoid duplicated computation.
 */
@Service
public class GatewayStatusService {

    private final BackendRegistry backendRegistry;
    private final LoadBalancingStrategyManager strategyManager;

    public GatewayStatusService(BackendRegistry backendRegistry,
                                LoadBalancingStrategyManager strategyManager) {
        this.backendRegistry = backendRegistry;
        this.strategyManager = strategyManager;
    }

    /**
     * Returns backend counts and active strategy summary.
     */
    public Map<String, Object> getBackendSummary() {
        List<BackendServer> all = backendRegistry.getAllBackends();
        List<BackendServer> healthy = backendRegistry.getHealthyBackends();
        long draining = all.stream().filter(BackendServer::isDraining).count();
        return Map.of(
                "healthyBackends", healthy.size(),
                "drainingBackends", draining,
                "totalBackends", all.size(),
                "strategy", strategyManager.getActiveStrategyName()
        );
    }
}
