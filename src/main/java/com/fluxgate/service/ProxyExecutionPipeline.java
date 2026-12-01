package com.fluxgate.service;

import com.fluxgate.model.BackendServer;
import com.fluxgate.model.CacheStatus;
import com.fluxgate.model.ProxyPipelineResult;
import com.fluxgate.model.ProxyResponse;
import com.fluxgate.resilience.CircuitBreakerManager;
import com.fluxgate.strategy.LoadBalancingStrategy;
import com.fluxgate.util.ProxyHeaderUtils;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Optional;

/**
 * Core orchestrator for reverse proxy dispatching:
 * executes load balancing strategy, circuit breaker checks, transparent in-flight failover,
 * SingleFlight request coalescing, and edge cache lifecycle.
 */
@Service
public class ProxyExecutionPipeline {

    private static final Logger log = LoggerFactory.getLogger(ProxyExecutionPipeline.class);

    private final BackendRegistry backendRegistry;
    private final LoadBalancingStrategy loadBalancingStrategy;
    private final ProxyService proxyService;
    private final CircuitBreakerManager circuitBreakerManager;
    private final ResponseCacheService responseCacheService;
    private final RequestCoalescingService requestCoalescingService;
    private final SessionAffinityService sessionAffinityService;

    public ProxyExecutionPipeline(BackendRegistry backendRegistry,
                                  LoadBalancingStrategy loadBalancingStrategy,
                                  ProxyService proxyService,
                                  CircuitBreakerManager circuitBreakerManager,
                                  ResponseCacheService responseCacheService,
                                  RequestCoalescingService requestCoalescingService) {
        this(backendRegistry, loadBalancingStrategy, proxyService, circuitBreakerManager,
                responseCacheService, requestCoalescingService, null);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public ProxyExecutionPipeline(BackendRegistry backendRegistry,
                                  LoadBalancingStrategy loadBalancingStrategy,
                                  ProxyService proxyService,
                                  CircuitBreakerManager circuitBreakerManager,
                                  ResponseCacheService responseCacheService,
                                  RequestCoalescingService requestCoalescingService,
                                  @org.springframework.beans.factory.annotation.Autowired(required = false) SessionAffinityService sessionAffinityService) {
        this.backendRegistry = backendRegistry;
        this.loadBalancingStrategy = loadBalancingStrategy;
        this.proxyService = proxyService;
        this.circuitBreakerManager = circuitBreakerManager;
        this.responseCacheService = responseCacheService;
        this.requestCoalescingService = requestCoalescingService;
        this.sessionAffinityService = sessionAffinityService;
    }

    /**
     * Context for a single proxy dispatch: request body, cache key, and routing/cache hints.
     * Groups the dispatch parameters into a single cohesive object.
     */
    public record DispatchContext(
            byte[] body,
            String cacheKey,
            boolean isCacheableMethod,
            boolean cacheBypassRequested,
            String requestId
    ) {
    }

    /**
     * Dispatches an incoming request through coalescing (if idempotent) or direct execution,
     * managing failovers, circuit state, distributed tracing, and edge cache.
     */
    public ProxyPipelineResult dispatch(HttpServletRequest request, DispatchContext context) {
        return dispatch(request, context.body(), context.cacheKey(), context.isCacheableMethod(),
                context.cacheBypassRequested(), context.requestId());
    }

    private ProxyPipelineResult dispatch(HttpServletRequest request,
                                       byte[] body,
                                       String cacheKey,
                                       boolean isCacheableMethod,
                                       boolean cacheBypassRequested,
                                       String requestId) {

        RequestCoalescingService.CoalescedResult coalescedResult;

        if (isCacheableMethod) {
            coalescedResult = requestCoalescingService.execute(cacheKey,
                    () -> executeWithFailover(request, body, cacheKey, true, cacheBypassRequested, requestId));
        } else {
            // State mutation: invalidate cache and dispatch directly without coalescing
            responseCacheService.invalidatePath(request.getRequestURI());
            RequestCoalescingService.CoalescedExecutionResult exec =
                    executeWithFailover(request, body, cacheKey, false, true, requestId);
            coalescedResult = new RequestCoalescingService.CoalescedResult(
                    exec.getResponse(), false, 0, exec.getOriginBackend(),
                    exec.getFailoverAttempts(), exec.getFailoverOrigin()
            );
        }

        boolean wasCoalesced = coalescedResult.isCoalesced();
        int waiterCount = coalescedResult.getWaiterCount();

        // Determine cache & coalescing status
        CacheStatus cacheStatus;
        if (wasCoalesced) {
            cacheStatus = CacheStatus.COALESCED;
        } else if (isCacheableMethod) {
            cacheStatus = cacheBypassRequested || !responseCacheService.isEnabled()
                    ? CacheStatus.BYPASS : CacheStatus.MISS;
        } else {
            cacheStatus = CacheStatus.BYPASS;
        }

        String routeLabel = coalescedResult.getOriginBackend();
        if (wasCoalesced) {
            routeLabel += " (SingleFlight Coalesced)";
        } else if (coalescedResult.getFailoverAttempts() > 0) {
            routeLabel += " (Failover from " + coalescedResult.getFailoverOrigin() + ")";
        }

        String circuitBreakerState = circuitBreakerManager
                .getCircuitBreaker(coalescedResult.getOriginBackend())
                .getState()
                .name();

        return new ProxyPipelineResult(
                coalescedResult.getResponse(),
                coalescedResult.getOriginBackend(),
                routeLabel,
                cacheStatus,
                wasCoalesced,
                waiterCount,
                circuitBreakerState,
                coalescedResult.getFailoverAttempts(),
                coalescedResult.getFailoverOrigin()
        );
    }

    /**
     * Executes backend forwarding with automatic in-flight failover protection on upstream failures.
     * Never forwards a request to a backend whose circuit breaker is OPEN.
     */
    private RequestCoalescingService.CoalescedExecutionResult executeWithFailover(
            HttpServletRequest request, byte[] body, String cacheKey, boolean isCacheableMethod,
            boolean cacheBypassRequested, String requestId) {

        BackendServer backend = selectInitialBackend(request, request.getRequestURI());

        // Validate the selected backend is permitted by its circuit breaker at dispatch time.
        // If the circuit tripped between selection and dispatch, fail over to an eligible alternate.
        if (!circuitBreakerManager.allowRequest(backend.getUrl())) {
            Optional<BackendServer> alternate = selectEligibleFailover(backend);
            if (alternate.isEmpty()) {
                throw new NoHealthyBackendException(
                        "No eligible backend available: primary circuit is open and no healthy alternate backends permit requests");
            }
            backend = alternate.get();
        }

        ProxyResponse proxyResponse;
        BackendServer activeBackend = backend;
        int failoverAttempts = 0;
        String failoverOrigin = null;

        try {
            proxyResponse = proxyService.forward(request, body, activeBackend, requestId);

            // Upstream 5xx: record failure and attempt failover to an eligible alternate
            if (proxyResponse.getStatusCode() >= 500) {
                String failureReason = "HTTP " + proxyResponse.getStatusCode() + " upstream error";
                circuitBreakerManager.recordFailure(activeBackend.getUrl(), failureReason);

                Optional<BackendServer> failoverOpt = selectEligibleFailover(activeBackend);
                if (failoverOpt.isPresent()) {
                    BackendServer alternate = failoverOpt.get();
                    failoverOrigin = activeBackend.getUrl();
                    activeBackend = alternate;
                    failoverAttempts++;
                    circuitBreakerManager.recordFailover(failoverOrigin);
                    log.warn("[IN-FLIGHT FAILOVER] Backend {} returned 5xx. Transparently rerouting request to alternate backend {}",
                            failoverOrigin, activeBackend.getUrl());
                    proxyResponse = proxyService.forward(request, body, activeBackend, requestId);
                } else {
                    throw new NoHealthyBackendException(
                            "No eligible backend available after upstream 5xx from " + activeBackend.getUrl());
                }
            }
        } catch (BadGatewayException | GatewayTimeoutException ex) {
            String failureReason = ex.getMessage();
            circuitBreakerManager.recordFailure(activeBackend.getUrl(), failureReason);

            Optional<BackendServer> failoverOpt = selectEligibleFailover(activeBackend);
            if (failoverOpt.isPresent()) {
                BackendServer alternate = failoverOpt.get();
                failoverOrigin = activeBackend.getUrl();
                activeBackend = alternate;
                failoverAttempts++;
                circuitBreakerManager.recordFailover(failoverOrigin);
                log.warn("[IN-FLIGHT FAILOVER] Backend {} failed ({}). Transparently rerouting request to alternate backend {}",
                        failoverOrigin, failureReason, activeBackend.getUrl());
                proxyResponse = proxyService.forward(request, body, activeBackend, requestId);
            } else {
                throw ex;
            }
        }

        if (proxyResponse.getStatusCode() < 500) {
            circuitBreakerManager.recordSuccess(activeBackend.getUrl());
        }

        // Cache successful idempotent responses unless bypass/auth context is active
        if (isCacheableMethod && !cacheBypassRequested && responseCacheService.isEnabled()
                && proxyResponse.getStatusCode() >= 200 && proxyResponse.getStatusCode() < 300) {
            responseCacheService.put(cacheKey, new ResponseCacheService.CacheEntry(
                    proxyResponse.getStatusCode(),
                    proxyResponse.getHeaders(),
                    proxyResponse.getBody(),
                    activeBackend.getUrl(),
                    0 // use the cache's default TTL
            ));
        }

        return new RequestCoalescingService.CoalescedExecutionResult(
                proxyResponse,
                activeBackend.getUrl(),
                failoverAttempts,
                failoverOrigin
        );
    }

    private BackendServer selectInitialBackend(HttpServletRequest request, String requestUri) {
        if (sessionAffinityService != null && sessionAffinityService.isEnabled() && request != null) {
            Optional<BackendServer> pinned = sessionAffinityService.resolvePinnedBackend(request);
            if (pinned.isPresent()) {
                BackendServer b = pinned.get();
                if (circuitBreakerManager.isRequestPermitted(b.getUrl())) {
                    return b;
                }
            }
        }

        List<BackendServer> permittedBackends = backendRegistry.getHealthyBackends().stream()
                .filter(b -> circuitBreakerManager.isRequestPermitted(b.getUrl()))
                .toList();

        List<BackendServer> selectionPool = !permittedBackends.isEmpty()
                ? permittedBackends
                : backendRegistry.getAllBackends();

        return loadBalancingStrategy.select(selectionPool)
                .orElseThrow(() -> new NoHealthyBackendException(
                        "No healthy backend instances available to handle the request: " + requestUri));
    }

    /**
     * Selects a failover backend that is healthy, not the failed one, and whose circuit breaker
     * permits a request at dispatch time. The {@code allowRequest} check is performed last to
     * avoid forwarding to a backend whose circuit tripped between candidate selection and dispatch.
     *
     * @return an eligible backend, or empty if none can safely receive traffic.
     */
    private Optional<BackendServer> selectEligibleFailover(BackendServer failedBackend) {
        List<BackendServer> candidates = backendRegistry.getHealthyBackends().stream()
                .filter(b -> !b.getUrl().equalsIgnoreCase(failedBackend.getUrl()))
                .filter(b -> circuitBreakerManager.isRequestPermitted(b.getUrl()))
                .toList();

        if (candidates.isEmpty()) {
            return Optional.empty();
        }

        BackendServer chosen = loadBalancingStrategy.select(candidates).orElse(null);
        if (chosen == null) {
            return Optional.empty();
        }

        // Real-time circuit check: never forward to a backend whose circuit is OPEN.
        if (!circuitBreakerManager.allowRequest(chosen.getUrl())) {
            return Optional.empty();
        }

        return Optional.of(chosen);
    }
}
