package com.fluxgate.controller;

import com.fluxgate.config.FluxGateProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fluxgate.model.CacheStatus;
import com.fluxgate.model.CachedResponse;
import com.fluxgate.model.ProxyPipelineResult;
import com.fluxgate.model.RateLimitResult;
import com.fluxgate.service.IpAccessControlService;
import com.fluxgate.service.ProxyExecutionPipeline;
import com.fluxgate.service.RateLimiterService;
import com.fluxgate.service.ResponseCacheService;
import com.fluxgate.service.TrafficMetricsService;
import com.fluxgate.util.ProxyHeaderUtils;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Catch-all reverse proxy controller: coordinates incoming requests across IP firewall filtering,
 * rate limiting, edge response cache, and the modular proxy execution pipeline.
 */
@RestController
public class ReverseProxyController {

    private final IpAccessControlService ipAccessControlService;
    private final RateLimiterService rateLimiterService;
    private final ResponseCacheService responseCacheService;
    private final TrafficMetricsService trafficMetricsService;
    private final ProxyExecutionPipeline pipeline;
    private final Set<String> trustedProxies;
    private final ObjectMapper objectMapper;
    private final com.fluxgate.service.SessionAffinityService sessionAffinityService;
    private final int maxRequestSizeBytes;
    private final java.util.concurrent.Semaphore concurrencyLimiter;

    public ReverseProxyController(IpAccessControlService ipAccessControlService,
                                  RateLimiterService rateLimiterService,
                                  ResponseCacheService responseCacheService,
                                  TrafficMetricsService trafficMetricsService,
                                  ProxyExecutionPipeline pipeline,
                                  FluxGateProperties properties) {
        this(ipAccessControlService, rateLimiterService, responseCacheService, trafficMetricsService, pipeline, properties, null);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public ReverseProxyController(IpAccessControlService ipAccessControlService,
                                  RateLimiterService rateLimiterService,
                                  ResponseCacheService responseCacheService,
                                  TrafficMetricsService trafficMetricsService,
                                  ProxyExecutionPipeline pipeline,
                                  FluxGateProperties properties,
                                  @org.springframework.beans.factory.annotation.Autowired(required = false) com.fluxgate.service.SessionAffinityService sessionAffinityService) {
        this.ipAccessControlService = ipAccessControlService;
        this.rateLimiterService = rateLimiterService;
        this.responseCacheService = responseCacheService;
        this.trafficMetricsService = trafficMetricsService;
        this.pipeline = pipeline;
        this.trustedProxies = properties.getSecurity() != null
                ? properties.getSecurity().getTrustedProxies().stream()
                    .map(String::trim)
                    .filter(s -> !s.isEmpty())
                    .collect(Collectors.toSet())
                : Set.of();
        this.objectMapper = new ObjectMapper();
        this.sessionAffinityService = sessionAffinityService;
        int maxReqBytes = properties.getProxy() != null ? properties.getProxy().getMaxRequestSizeBytes() : 10 * 1024 * 1024;
        this.maxRequestSizeBytes = Math.max(0, maxReqBytes);
        int maxConc = properties.getProxy() != null ? properties.getProxy().getMaxConcurrentRequests() : 2000;
        this.concurrencyLimiter = maxConc > 0 ? new java.util.concurrent.Semaphore(maxConc) : null;
    }

    /**
     * Builds a structured JSON error response for gateway-level errors (firewall blocks,
     * rate limiting, etc.). Shared by {@link #handleIpBlocked} and {@link #handleRateLimitExceeded}
     * to avoid duplicating JSON serialization and response construction.
     */
    private ResponseEntity<byte[]> errorResponse(HttpStatus status, String error, String message,
                                                 String clientIp, String requestId, HttpHeaders headers,
                                                 Map<String, Object> extra) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error", error);
        body.put("message", message);
        body.put("clientIp", clientIp);
        body.put("requestId", requestId);
        if (extra != null) {
            body.putAll(extra);
        }
        try {
            return ResponseEntity.status(status)
                    .headers(headers)
                    .body(objectMapper.writeValueAsBytes(body));
        } catch (IOException e) {
            throw new IllegalStateException("Failed to serialize error response", e);
        }
    }

    /**
     * Records traffic metrics for a completed proxy dispatch.
     */
    private void recordMetrics(String clientIp, String method, String uri, ProxyPipelineResult result) {
        trafficMetricsService.record(
                clientIp,
                method,
                uri,
                result.routeLabel(),
                result.response().getStatusCode(),
                result.response().getLatencyMs(),
                false,
                result.cacheStatus()
        );
    }

    /**
     * Builds enriched response headers from a proxy pipeline result.
     */
    private HttpHeaders enrichResponse(ProxyPipelineResult result, RateLimitResult rateLimitResult,
                                       String requestId, boolean isSecure) {
        ProxyHeaderUtils.ResponseEnrichment enrichment = new ProxyHeaderUtils.ResponseEnrichment(
                result.cacheStatus(),
                result.coalesced(),
                result.waiterCount(),
                rateLimitResult,
                result.circuitBreakerState(),
                result.failoverAttempts(),
                result.failoverOrigin(),
                result.originBackend(),
                requestId
        );
        HttpHeaders headers = ProxyHeaderUtils.createProxiedResponseHeaders(result.response(), enrichment);
        if (sessionAffinityService != null && sessionAffinityService.isEnabled() && result.originBackend() != null) {
            headers.add("Set-Cookie", sessionAffinityService.createAffinityCookie(result.originBackend(), isSecure));
            headers.set("X-FluxGate-Affinity", result.originBackend());
        }
        return headers;
    }

    @RequestMapping(value = "/**")
    public ResponseEntity<byte[]> handleRequest(
            HttpServletRequest request,
            @RequestBody(required = false) byte[] body) {

        String uri = request.getRequestURI();
        if ("/".equals(uri) || "/dashboard".equals(uri)) {
            return ResponseEntity.ok()
                    .header("Content-Type", "text/html; charset=UTF-8")
                    .body(DashboardController.DASHBOARD_HTML.getBytes(StandardCharsets.UTF_8));
        }

        // Only trust X-Forwarded-For when the immediate sender is a configured trusted proxy.
        // Otherwise, use the direct socket remote address to prevent IP spoofing.
        String clientIp = ProxyHeaderUtils.extractClientIp(request, trustedProxies);
        String requestId = ProxyHeaderUtils.resolveRequestId(request);

        // 0. Request Payload Size Guard (prevents memory exhaustion from oversized payloads)
        long contentLength = request.getContentLengthLong();
        if (maxRequestSizeBytes > 0 && ((contentLength > maxRequestSizeBytes) || (body != null && body.length > maxRequestSizeBytes))) {
            HttpHeaders headers = new HttpHeaders();
            headers.set("X-Request-Id", requestId);
            return errorResponse(HttpStatus.PAYLOAD_TOO_LARGE, "Payload Too Large",
                    "Request body exceeds maximum allowed size of " + maxRequestSizeBytes + " bytes.",
                    clientIp, requestId, headers, null);
        }

        // 1. IP Access Control Firewall
        if (!ipAccessControlService.isAllowed(clientIp)) {
            return handleIpBlocked(request, uri, clientIp, requestId);
        }

        // 2. Rate Limiting Check (Global + Per-IP)
        RateLimitResult rateLimitResult = rateLimiterService.tryConsume(clientIp);
        if (!rateLimitResult.isAllowed()) {
            return handleRateLimitExceeded(request, uri, clientIp, rateLimitResult, requestId);
        }

        // 2b. Concurrency Bulkhead (sheds excess concurrent load before exhausting threads/sockets)
        if (concurrencyLimiter != null && !concurrencyLimiter.tryAcquire()) {
            HttpHeaders headers = new HttpHeaders();
            headers.set("X-Request-Id", requestId);
            headers.set("Retry-After", "1");
            return errorResponse(HttpStatus.SERVICE_UNAVAILABLE, "Service Unavailable",
                    "Gateway concurrency limit reached. Please retry shortly.",
                    clientIp, requestId, headers, null);
        }

        try {
            String method = request.getMethod();
            String queryString = request.getQueryString();
            String cacheKey = ProxyHeaderUtils.buildCacheKey(method, uri, queryString);
            boolean isCacheableMethod = "GET".equalsIgnoreCase(method) || "HEAD".equalsIgnoreCase(method);
            boolean hasAuthContext = request.getHeader("Authorization") != null || request.getHeader("Cookie") != null;
            boolean cacheBypassRequested = ProxyHeaderUtils.isBypassCacheRequested(request) || hasAuthContext;

            ProxyExecutionPipeline.DispatchContext context = new ProxyExecutionPipeline.DispatchContext(
                    body, cacheKey, isCacheableMethod, cacheBypassRequested, requestId
            );

            // 3. Edge Cache Lookup for idempotent read requests
            if (isCacheableMethod && !cacheBypassRequested && responseCacheService.isEnabled()) {
                Optional<CachedResponse> cachedOpt = responseCacheService.get(cacheKey);
                if (cachedOpt.isPresent()) {
                    return handleCacheHit(cachedOpt.get(), clientIp, method, uri, rateLimitResult, requestId);
                }
            }

            // 4. Dispatch through modular execution pipeline (coalescing, circuit breakers, failover, tracing)
            ProxyPipelineResult result = pipeline.dispatch(request, context);

            // 5. Record traffic metrics
            recordMetrics(clientIp, method, uri, result);

            // 6. Enrich and return response
            HttpHeaders responseHeaders = enrichResponse(result, rateLimitResult, requestId, request.isSecure());

            return ResponseEntity
                    .status(result.response().getStatusCode())
                    .headers(responseHeaders)
                    .body(result.response().getBody());
        } finally {
            if (concurrencyLimiter != null) {
                concurrencyLimiter.release();
            }
        }
    }

    private ResponseEntity<byte[]> handleIpBlocked(
            HttpServletRequest request, String uri, String clientIp, String requestId) {

        trafficMetricsService.record(
                clientIp,
                request.getMethod(),
                uri,
                "BLOCKED_BY_FIREWALL",
                HttpStatus.FORBIDDEN.value(),
                0,
                true,
                CacheStatus.BYPASS
        );

        HttpHeaders headers = ProxyHeaderUtils.createForbiddenHeaders(requestId);
        return errorResponse(HttpStatus.FORBIDDEN, "Forbidden",
                "Access denied by gateway firewall policy.", clientIp, requestId, headers, null);
    }

    private ResponseEntity<byte[]> handleRateLimitExceeded(
            HttpServletRequest request, String uri, String clientIp, RateLimitResult rateLimitResult, String requestId) {

        trafficMetricsService.record(
                clientIp,
                request.getMethod(),
                uri,
                "RATE_LIMITED",
                HttpStatus.TOO_MANY_REQUESTS.value(),
                0,
                true,
                CacheStatus.THROTTLED
        );

        HttpHeaders headers = ProxyHeaderUtils.createRateLimitHeaders(rateLimitResult, requestId);
        Map<String, Object> extra = Map.of(
                "limit", rateLimitResult.getCapacity(),
                "retryAfterSeconds", rateLimitResult.getResetSeconds()
        );
        return errorResponse(HttpStatus.TOO_MANY_REQUESTS, "Too Many Requests",
                "Rate limit exceeded. Please throttle requests.", clientIp, requestId, headers, extra);
    }

    private ResponseEntity<byte[]> handleCacheHit(
            CachedResponse cached, String clientIp, String method, String uri, RateLimitResult rateLimitResult, String requestId) {

        trafficMetricsService.record(
                clientIp,
                method,
                uri,
                cached.getOriginBackend() + " (Edge Cache)",
                cached.getStatusCode(),
                0,
                false,
                CacheStatus.HIT
        );

        HttpHeaders responseHeaders = ProxyHeaderUtils.createCacheHitHeaders(cached, rateLimitResult, requestId);
        return ResponseEntity
                .status(cached.getStatusCode())
                .headers(responseHeaders)
                .body(cached.getBody());
    }
}
