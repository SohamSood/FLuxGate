package com.fluxgate.model;

/**
 * Encapsulates the execution result of the proxy pipeline dispatch,
 * including origin backend routing, in-flight failover details,
 * and SingleFlight coalescing metadata.
 */
public record ProxyPipelineResult(
        ProxyResponse response,
        String originBackend,
        String routeLabel,
        CacheStatus cacheStatus,
        boolean coalesced,
        int waiterCount,
        String circuitBreakerState,
        int failoverAttempts,
        String failoverOrigin
) {
}
