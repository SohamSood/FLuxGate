package com.fluxgate.service;

import com.fluxgate.config.FluxGateProperties;
import com.fluxgate.model.BackendServer;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Periodically probes backend instances at their /health endpoints and updates health state.
 * Employs Java 21 Virtual Threads to probe all backends concurrently without sequential blocking.
 */
@Service
public class HealthCheckService {

    private static final Logger log = LoggerFactory.getLogger(HealthCheckService.class);

    private final BackendRegistry backendRegistry;
    private final HttpClient httpClient;
    private final FluxGateProperties properties;
    private final ExecutorService executor;
    private final boolean ownsExecutor;

    public HealthCheckService(BackendRegistry backendRegistry, HttpClient httpClient, FluxGateProperties properties) {
        this(backendRegistry, httpClient, properties, null);
    }

    @Autowired
    public HealthCheckService(BackendRegistry backendRegistry,
                              HttpClient httpClient,
                              FluxGateProperties properties,
                              @Autowired(required = false) @Qualifier("virtualThreadExecutor") ExecutorService executor) {
        this.backendRegistry = backendRegistry;
        this.httpClient = httpClient;
        this.properties = properties;
        if (executor != null) {
            this.executor = executor;
            this.ownsExecutor = false;
        } else {
            this.executor = Executors.newVirtualThreadPerTaskExecutor();
            this.ownsExecutor = true;
        }
    }

    @Scheduled(fixedDelayString = "${fluxgate.health-check.interval-ms:10000}", initialDelay = 2000)
    public void runPeriodicHealthChecks() {
        if (!properties.getHealthCheck().isEnabled()) {
            return;
        }

        List<BackendServer> backends = backendRegistry.getAllBackends();
        if (backends.isEmpty()) {
            return;
        }

        List<CompletableFuture<Void>> futures = backends.stream()
                .map(backend -> CompletableFuture.runAsync(() -> checkBackend(backend), executor))
                .toList();

        try {
            CompletableFuture.allOf(futures.toArray(new CompletableFuture[0])).join();
        } catch (Exception ex) {
            log.warn("Health check concurrent execution encountered error: {}", ex.getMessage());
        }
    }

    @PreDestroy
    public void shutdown() {
        if (ownsExecutor && executor != null && !executor.isShutdown()) {
            executor.shutdown();
        }
    }

    public boolean checkBackend(BackendServer backend) {
        String healthUrl = backend.getUrl() + properties.getHealthCheck().getHealthPath();
        boolean previousState = backend.isHealthy();

        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(healthUrl))
                    .timeout(Duration.ofMillis(properties.getHealthCheck().getTimeoutMs()))
                    .GET()
                    .build();

            HttpResponse<Void> response = httpClient.send(request, HttpResponse.BodyHandlers.discarding());
            int code = response.statusCode();

            if (code >= 200 && code < 300) {
                backend.markHealthy();
                if (!previousState) {
                    log.info("[HEALTH RECOVERED] Backend {} is now HEALTHY (status: {})", backend.getUrl(), code);
                }
                return true;
            } else {
                String reason = "HTTP status " + code;
                backend.markUnhealthy(reason);
                if (previousState) {
                    log.warn("[HEALTH FAILED] Backend {} marked UNHEALTHY (status: {})", backend.getUrl(), code);
                }
                return false;
            }
        } catch (HttpTimeoutException te) {
            String reason = "Health check timed out after " + properties.getHealthCheck().getTimeoutMs() + "ms";
            backend.markUnhealthy(reason);
            if (previousState) {
                log.warn("[HEALTH TIMEOUT] Backend {} marked UNHEALTHY: {}", backend.getUrl(), reason);
            }
            return false;
        } catch (Exception ex) {
            String reason = ex.getClass().getSimpleName() + ": " + ex.getMessage();
            backend.markUnhealthy(reason);
            if (previousState) {
                log.warn("[HEALTH UNREACHABLE] Backend {} marked UNHEALTHY: {}", backend.getUrl(), reason);
            }
            return false;
        }
    }
}
