package com.fluxgate.service;

import com.fluxgate.config.FluxGateProperties;
import com.fluxgate.model.BackendServer;
import com.fluxgate.model.ProxyResponse;
import com.fluxgate.util.ProxyHeaderUtils;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Executes transparent HTTP request forwarding to an upstream backend and returns the response.
 */
@Service
public class ProxyService {

    private static final Logger log = LoggerFactory.getLogger(ProxyService.class);

    private final HttpClient httpClient;
    private final FluxGateProperties properties;
    private final Set<String> trustedProxies;

    public ProxyService(HttpClient httpClient, FluxGateProperties properties) {
        this.httpClient = httpClient;
        this.properties = properties;
        this.trustedProxies = properties.getSecurity() != null && properties.getSecurity().getTrustedProxies() != null
                ? properties.getSecurity().getTrustedProxies().stream()
                    .map(String::trim)
                    .filter(s -> !s.isEmpty())
                    .collect(Collectors.toSet())
                : Set.of();
    }

    /**
     * Forwards the incoming request to the chosen backend server.
     */
    public ProxyResponse forward(HttpServletRequest request, byte[] body, BackendServer backend) {
        return forward(request, body, backend, ProxyHeaderUtils.resolveRequestId(request));
    }

    /**
     * Forwards the incoming request with distributed tracing correlation ID.
     */
    public ProxyResponse forward(HttpServletRequest request, byte[] body, BackendServer backend, String requestId) {
        String method = request.getMethod();
        String requestUri = request.getRequestURI();
        String queryString = request.getQueryString();

        String targetUrl = ProxyHeaderUtils.buildTargetUrl(backend.getUrl(), requestUri, queryString);
        long startTime = System.currentTimeMillis();

        backend.incrementRequests();

        try {
            HttpRequest.Builder requestBuilder = HttpRequest.newBuilder()
                    .uri(URI.create(targetUrl))
                    .timeout(Duration.ofMillis(properties.getProxy().getReadTimeoutMs()));

            // Copy allowed headers and inject standard X-Forwarded-* and X-Request-Id headers
            ProxyHeaderUtils.copyRequestHeaders(request, requestBuilder, backend, requestId, trustedProxies);

            // Set HTTP method and body payload
            setMethodAndBody(requestBuilder, method, body);

            HttpRequest upstreamRequest = requestBuilder.build();
            HttpResponse<byte[]> upstreamResponse = httpClient.send(upstreamRequest, HttpResponse.BodyHandlers.ofByteArray());

            byte[] responseBody = upstreamResponse.body();
            int maxBytes = properties.getProxy().getMaxResponseSizeBytes();
            if (maxBytes > 0 && responseBody != null && responseBody.length > maxBytes) {
                log.error("[RESPONSE OVERFLOW] Response size {} bytes exceeds configured limit {} bytes from {}",
                        responseBody.length, maxBytes, backend.getUrl());
                throw new BadGatewayException(
                        "Upstream response body size (" + responseBody.length + " bytes) exceeds maximum allowed buffer (" + maxBytes + " bytes)",
                        backend.getUrl()
                );
            }

            long latencyMs = System.currentTimeMillis() - startTime;
            int statusCode = upstreamResponse.statusCode();

            // Extract response headers and enrich with proxy diagnostic telemetry
            HttpHeaders responseHeaders = ProxyHeaderUtils.extractResponseHeaders(upstreamResponse.headers().map());
            responseHeaders.set("X-Proxy-By", "FluxGate");
            if (properties.getSecurity() == null || properties.getSecurity().isExposeBackendTopology()) {
                responseHeaders.set("X-Upstream-Backend", backend.getUrl());
            }
            responseHeaders.set("X-Proxy-Latency", latencyMs + "ms");

            log.info("[PROXY] RequestId={} Method={} Path={} Query={} Backend={} Status={} Latency={}ms",
                    requestId, method, requestUri, (queryString != null ? queryString : "-"), backend.getUrl(), statusCode, latencyMs);

            return new ProxyResponse(statusCode, responseHeaders, responseBody, latencyMs);

        } catch (HttpTimeoutException te) {
            long latencyMs = System.currentTimeMillis() - startTime;
            backend.markUnhealthy("Read timeout after " + latencyMs + "ms");
            log.error("[TIMEOUT] Backend {} timed out serving {} {} after {}ms",
                    backend.getUrl(), method, requestUri, latencyMs);
            throw new GatewayTimeoutException(
                    "Backend timed out after " + properties.getProxy().getReadTimeoutMs() + "ms",
                    backend.getUrl(),
                    te
            );

        } catch (IOException | InterruptedException ioEx) {
            long latencyMs = System.currentTimeMillis() - startTime;
            backend.markUnhealthy("Connection failed: " + ioEx.getMessage());
            log.error("[BAD GATEWAY] Connection failed to backend {} for {} {}: {}",
                    backend.getUrl(), method, requestUri, ioEx.getMessage());

            if (ioEx instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }

            throw new BadGatewayException(
                    "Failed to communicate with upstream backend: " + ioEx.getMessage(),
                    backend.getUrl(),
                    ioEx
            );
        } finally {
            backend.decrementActiveRequests();
        }
    }

    private void setMethodAndBody(HttpRequest.Builder builder, String method, byte[] body) {
        HttpRequest.BodyPublisher publisher;
        if (body != null && body.length > 0) {
            publisher = HttpRequest.BodyPublishers.ofByteArray(body);
        } else {
            publisher = HttpRequest.BodyPublishers.noBody();
        }

        builder.method(method.toUpperCase(), publisher);
    }
}
