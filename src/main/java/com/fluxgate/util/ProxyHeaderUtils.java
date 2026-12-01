package com.fluxgate.util;

import com.fluxgate.model.BackendServer;
import com.fluxgate.model.CacheStatus;
import com.fluxgate.model.CachedResponse;
import com.fluxgate.model.ProxyResponse;
import com.fluxgate.model.RateLimitResult;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;

import java.net.http.HttpRequest;
import java.util.*;

/**
 * Utility methods for HTTP header parsing, client IP resolution,
 * request tracing ID generation, hop-by-hop header stripping (RFC 7230 §6.1),
 * security header injection, and proxy response decoration.
 */
public final class ProxyHeaderUtils {

    private ProxyHeaderUtils() {}

    /**
     * Hop-by-hop headers that must not be forwarded by an HTTP proxy (RFC 7230 §6.1).
     */
    public static final Set<String> HOP_BY_HOP_HEADERS = Set.of(
            "connection",
            "keep-alive",
            "proxy-authenticate",
            "proxy-authorization",
            "te",
            "trailer",
            "trailers",
            "transfer-encoding",
            "upgrade",
            "host",
            "content-length"
    );

    /**
     * Resolves the client IP. By default (no trusted proxies configured), the direct
     * socket remote address is returned and {@code X-Forwarded-For} / {@code X-Real-IP}
     * are never trusted, preventing IP spoofing.
     *
     * @param request the incoming HTTP request
     * @return the verified client IP address
     */
    public static String extractClientIp(HttpServletRequest request) {
        return extractClientIp(request, Set.of());
    }

    /**
     * Resolves the client IP, trusting proxy headers only when the immediate connection
     * originates from a configured trusted proxy. This prevents a client from spoofing
     * {@code X-Forwarded-For} to bypass rate limiting or IP filtering.
     *
     * @param request        the incoming HTTP request
     * @param trustedProxies trusted proxy addresses or CIDR ranges (may be empty)
     * @return the verified client IP address
     */
    public static String extractClientIp(HttpServletRequest request, Set<String> trustedProxies) {
        String remoteAddr = request.getRemoteAddr() != null ? request.getRemoteAddr() : "127.0.0.1";

        // Only trust forwarded headers when the direct sender is a known, trusted proxy.
        if (isTrustedProxy(remoteAddr, trustedProxies)) {
            String xForwardedFor = request.getHeader("X-Forwarded-For");
            if (xForwardedFor != null && !xForwardedFor.isBlank()) {
                // X-Forwarded-For format: client, proxy1, proxy2 (left to right)
                String clientIp = xForwardedFor.split(",")[0].trim();
                if (clientIp != null && !clientIp.isEmpty()) {
                    return clientIp;
                }
            }
            String realIp = request.getHeader("X-Real-IP");
            if (realIp != null && !realIp.isBlank()) {
                return realIp.trim();
            }
        }

        return remoteAddr;
    }

    /**
     * Determines whether an IP address is a trusted proxy based on exact matches or CIDR ranges.
     */
    public static boolean isTrustedProxy(String ip, Set<String> trustedProxies) {
        if (ip == null || ip.isBlank() || trustedProxies == null || trustedProxies.isEmpty()) {
            return false;
        }
        for (String entry : trustedProxies) {
            if (entry == null || entry.isBlank()) {
                continue;
            }
            String trimmed = entry.trim();
            if (trimmed.contains("/")) {
                if (isIpInCidr(ip, trimmed)) {
                    return true;
                }
            } else if (trimmed.equalsIgnoreCase(ip)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isIpInCidr(String ip, String cidr) {
        String[] parts = cidr.split("/", 2);
        if (parts.length != 2) {
            return false;
        }
        String network = parts[0].trim();
        int prefix;
        try {
            prefix = Integer.parseInt(parts[1].trim());
        } catch (NumberFormatException e) {
            return false;
        }
        if (prefix < 0 || prefix > 32) {
            return false;
        }

        long ipLong = ipToLong(ip);
        long netLong = ipToLong(network);
        if (ipLong == -1L || netLong == -1L) {
            return false;
        }

        long mask = (prefix == 0) ? 0L : (~0L << (32 - prefix));
        return (ipLong & mask) == (netLong & mask);
    }

    private static long ipToLong(String ip) {
        try {
            String[] octets = ip.split("\\.");
            if (octets.length != 4) {
                return -1L;
            }
            long result = 0;
            for (String octet : octets) {
                int val = Integer.parseInt(octet.trim());
                if (val < 0 || val > 255) {
                    return -1L;
                }
                result = (result << 8) | val;
            }
            return result;
        } catch (NumberFormatException e) {
            return -1L;
        }
    }

    /**
     * Resolves or generates a unique correlation request ID for distributed tracing.
     */
    public static String resolveRequestId(HttpServletRequest request) {
        String id = request.getHeader("X-Request-Id");
        if (id == null || id.isBlank()) {
            id = request.getHeader("X-Correlation-Id");
        }
        if (id == null || id.isBlank()) {
            id = UUID.randomUUID().toString();
        }
        return id.trim();
    }

    /**
     * Detects whether the client explicitly requested cache bypass via Cache-Control or Pragma headers.
     */
    public static boolean isBypassCacheRequested(HttpServletRequest request) {
        String cacheControl = request.getHeader("Cache-Control");
        String pragma = request.getHeader("Pragma");
        return (cacheControl != null && (cacheControl.contains("no-cache") || cacheControl.contains("no-store")))
                || "no-cache".equalsIgnoreCase(pragma);
    }

    /**
     * Constructs the full upstream target URL.
     */
    public static String buildTargetUrl(String backendUrl, String requestUri, String queryString) {
        if (queryString != null && !queryString.isBlank()) {
            return backendUrl + requestUri + "?" + queryString;
        }
        return backendUrl + requestUri;
    }

    /**
     * Generates a unique cache key based on HTTP method, path, and query parameters.
     */
    public static String buildCacheKey(String method, String uri, String queryString) {
        return method + ":" + uri + (queryString != null && !queryString.isBlank() ? "?" + queryString : "");
    }

    /**
     * Headers controlled by the proxy that must not be blindly copied from untrusted clients.
     */
    private static final Set<String> PROXY_CONTROLLED_HEADERS = Set.of(
            "x-forwarded-for",
            "x-real-ip",
            "x-forwarded-proto",
            "x-forwarded-host",
            "x-forwarded-port"
    );

    /**
     * Copies allowable incoming request headers to the upstream HttpRequest builder,
     * stripping hop-by-hop headers and adding standard X-Forwarded-* and X-Request-Id headers.
     */
    public static void copyRequestHeaders(HttpServletRequest request, HttpRequest.Builder builder, BackendServer backend) {
        copyRequestHeaders(request, builder, backend, resolveRequestId(request), Set.of());
    }

    public static void copyRequestHeaders(HttpServletRequest request, HttpRequest.Builder builder, BackendServer backend, String requestId) {
        copyRequestHeaders(request, builder, backend, requestId, Set.of());
    }

    public static void copyRequestHeaders(HttpServletRequest request,
                                          HttpRequest.Builder builder,
                                          BackendServer backend,
                                          String requestId,
                                          Set<String> trustedProxies) {
        String remoteAddr = request.getRemoteAddr() != null ? request.getRemoteAddr() : "127.0.0.1";
        boolean fromTrustedProxy = isTrustedProxy(remoteAddr, trustedProxies);

        Enumeration<String> headerNames = request.getHeaderNames();
        if (headerNames != null) {
            while (headerNames.hasMoreElements()) {
                String headerName = headerNames.nextElement();
                if (headerName == null) continue;

                String lower = headerName.toLowerCase();
                if (HOP_BY_HOP_HEADERS.contains(lower) || PROXY_CONTROLLED_HEADERS.contains(lower)) {
                    continue;
                }

                Enumeration<String> values = request.getHeaders(headerName);
                if (values != null) {
                    while (values.hasMoreElements()) {
                        String value = values.nextElement();
                        if (value != null) {
                            try {
                                builder.header(headerName, value);
                            } catch (IllegalArgumentException ignored) {
                                // Ignore restricted or malformed headers
                            }
                        }
                    }
                }
            }
        }

        // Add standard X-Forwarded-* headers without trusting spoofed headers from untrusted clients.
        String forwardedFor = remoteAddr;
        if (fromTrustedProxy) {
            String existingXff = request.getHeader("X-Forwarded-For");
            if (existingXff != null && !existingXff.isBlank()) {
                forwardedFor = existingXff + ", " + remoteAddr;
            }
        }
        builder.header("X-Forwarded-For", forwardedFor);
        builder.header("X-Forwarded-Proto", fromTrustedProxy && request.getHeader("X-Forwarded-Proto") != null
                ? request.getHeader("X-Forwarded-Proto") : request.getScheme());
        builder.header("X-Forwarded-Host", fromTrustedProxy && request.getHeader("X-Forwarded-Host") != null
                ? request.getHeader("X-Forwarded-Host")
                : (request.getHeader("Host") != null ? request.getHeader("Host") : request.getServerName()));
        builder.header("X-Forwarded-Port", fromTrustedProxy && request.getHeader("X-Forwarded-Port") != null
                ? request.getHeader("X-Forwarded-Port") : String.valueOf(request.getServerPort()));
        if (requestId != null && !requestId.isBlank()) {
            builder.header("X-Request-Id", requestId);
        }
    }

    /**
     * Extracts response headers from upstream response map, stripping hop-by-hop headers.
     */
    public static HttpHeaders extractResponseHeaders(Map<String, List<String>> upstreamHeaders) {
        HttpHeaders headers = new HttpHeaders();
        for (Map.Entry<String, List<String>> entry : upstreamHeaders.entrySet()) {
            String name = entry.getKey();
            if (name == null) continue;

            if (HOP_BY_HOP_HEADERS.contains(name.toLowerCase())) {
                continue;
            }

            for (String val : entry.getValue()) {
                headers.add(name, val);
            }
        }
        return headers;
    }

    /**
     * Injects standard enterprise gateway security headers.
     */
    public static void applySecurityHeaders(HttpHeaders headers, String requestId) {
        if (requestId != null && !requestId.isBlank()) {
            headers.set("X-Request-Id", requestId);
        }
        headers.set("X-Content-Type-Options", "nosniff");
        headers.set("X-Frame-Options", "SAMEORIGIN");
    }

    /**
     * Builds HTTP headers for a 403 Forbidden response (IP Access Control firewall).
     */
    public static HttpHeaders createForbiddenHeaders(String requestId) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("X-Proxy-By", "FluxGate-Firewall");
        applySecurityHeaders(headers, requestId);
        return headers;
    }

    /**
     * Builds HTTP headers for a 429 Too Many Requests response.
     */
    public static HttpHeaders createRateLimitHeaders(RateLimitResult rateLimitResult) {
        return createRateLimitHeaders(rateLimitResult, null);
    }

    public static HttpHeaders createRateLimitHeaders(RateLimitResult rateLimitResult, String requestId) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("Retry-After", String.valueOf(rateLimitResult.getResetSeconds()));
        headers.set("X-RateLimit-Limit", String.valueOf(rateLimitResult.getCapacity()));
        headers.set("X-RateLimit-Remaining", "0");
        headers.set("X-RateLimit-Reset", String.valueOf(rateLimitResult.getResetSeconds()));
        headers.set("X-Proxy-By", "FluxGate-RateLimiter");
        applySecurityHeaders(headers, requestId);
        return headers;
    }

    /**
     * Builds HTTP headers for a Cache HIT response.
     */
    public static HttpHeaders createCacheHitHeaders(CachedResponse cached, RateLimitResult rateLimitResult) {
        return createCacheHitHeaders(cached, rateLimitResult, null);
    }

    public static HttpHeaders createCacheHitHeaders(CachedResponse cached, RateLimitResult rateLimitResult, String requestId) {
        HttpHeaders responseHeaders = new HttpHeaders();
        responseHeaders.addAll(cached.getHeaders());
        responseHeaders.set("X-Cache", "HIT");
        responseHeaders.set("Age", String.valueOf(cached.getAgeSeconds()));
        responseHeaders.set("X-Cache-TTL", String.valueOf(cached.getRemainingTtlSeconds()));
        responseHeaders.set("X-Proxy-Latency", "0ms (Edge Cache)");
        responseHeaders.set("X-Upstream-Backend", cached.getOriginBackend());
        responseHeaders.set("X-RateLimit-Limit", String.valueOf(rateLimitResult.getCapacity()));
        responseHeaders.set("X-RateLimit-Remaining", String.valueOf(rateLimitResult.getRemainingTokens()));
        responseHeaders.set("X-Circuit-Breaker", "BYPASS (Edge Cache)");
        responseHeaders.set("X-Failover-Attempts", "0");
        applySecurityHeaders(responseHeaders, requestId);
        return responseHeaders;
    }

    /**
     * Metadata for enriching a proxied response with telemetry, cache status, and routing headers.
     * Groups the enrichment parameters into a single cohesive object.
     */
    public record ResponseEnrichment(
            CacheStatus cacheStatus,
            boolean coalesced,
            int waiterCount,
            RateLimitResult rateLimitResult,
            String circuitBreakerState,
            int failoverAttempts,
            String failoverOrigin,
            String originBackend,
            String requestId
    ) {
    }

    /**
     * Enriches upstream proxy response headers with telemetry, cache status, and routing metadata.
     */
    public static HttpHeaders createProxiedResponseHeaders(ProxyResponse proxyResponse,
                                                           ResponseEnrichment enrichment) {
        HttpHeaders responseHeaders = new HttpHeaders();
        responseHeaders.addAll(proxyResponse.getHeaders());
        responseHeaders.set("X-Cache", enrichment.cacheStatus().toString());
        responseHeaders.set("X-Coalesced", String.valueOf(enrichment.coalesced()));
        responseHeaders.set("X-Coalesced-Waiters", String.valueOf(enrichment.waiterCount()));
        responseHeaders.set("X-RateLimit-Limit", String.valueOf(enrichment.rateLimitResult().getCapacity()));
        responseHeaders.set("X-RateLimit-Remaining", String.valueOf(enrichment.rateLimitResult().getRemainingTokens()));
        responseHeaders.set("X-Circuit-Breaker", enrichment.circuitBreakerState());
        responseHeaders.set("X-Failover-Attempts", String.valueOf(enrichment.failoverAttempts()));
        if (enrichment.failoverOrigin() != null) {
            responseHeaders.set("X-Failover-Origin", enrichment.failoverOrigin());
            responseHeaders.set("X-Failover-Target", enrichment.originBackend());
        }
        applySecurityHeaders(responseHeaders, enrichment.requestId());
        return responseHeaders;
    }
}
