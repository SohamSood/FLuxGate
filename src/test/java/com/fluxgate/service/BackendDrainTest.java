package com.fluxgate.service;

import com.fluxgate.config.FluxGateProperties;
import com.fluxgate.model.BackendServer;
import com.fluxgate.strategy.LoadBalancingStrategyManager;
import com.fluxgate.strategy.RoundRobinStrategy;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class BackendDrainTest {

    private BackendRegistry backendRegistry;
    private GatewayStatusService gatewayStatusService;

    @BeforeEach
    void setUp() {
        FluxGateProperties props = new FluxGateProperties();
        props.setBackends(List.of("http://localhost:8081", "http://localhost:8082", "http://localhost:8083"));

        backendRegistry = new BackendRegistry(props);
        backendRegistry.init();

        RoundRobinStrategy rr = new RoundRobinStrategy();
        LoadBalancingStrategyManager strategyManager = new LoadBalancingStrategyManager(List.of(rr), rr);
        gatewayStatusService = new GatewayStatusService(backendRegistry, strategyManager);
    }

    @Test
    @DisplayName("Should mark backend as draining and exclude from healthy pool")
    void testDrainingExcludesFromHealthyPool() {
        assertEquals(3, backendRegistry.getHealthyBackends().size());

        // Drain one node
        boolean drained = backendRegistry.setBackendDraining("http://localhost:8082", true);
        assertTrue(drained);

        BackendServer node2 = backendRegistry.findByUrl("http://localhost:8082").orElseThrow();
        assertTrue(node2.isDraining());

        // Healthy pool should now have only 2 nodes
        List<BackendServer> healthy = backendRegistry.getHealthyBackends();
        assertEquals(2, healthy.size());
        assertFalse(healthy.stream().anyMatch(b -> b.getUrl().equals("http://localhost:8082")));

        // All backends still has 3
        assertEquals(3, backendRegistry.getAllBackends().size());

        // GatewayStatusService summary includes draining count
        Map<String, Object> summary = gatewayStatusService.getBackendSummary();
        assertEquals(2, summary.get("healthyBackends"));
        assertEquals(1L, summary.get("drainingBackends"));
        assertEquals(3, summary.get("totalBackends"));

        // Undrain node
        boolean undrained = backendRegistry.setBackendDraining("http://localhost:8082", false);
        assertTrue(undrained);
        assertFalse(node2.isDraining());
        assertEquals(3, backendRegistry.getHealthyBackends().size());
    }
}
