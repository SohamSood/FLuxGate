package com.fluxgate.controller.routing;

import com.fluxgate.config.FluxGateProperties;
import com.fluxgate.model.BackendServer;
import com.fluxgate.resilience.CircuitBreakerManager;
import com.fluxgate.service.BackendRegistry;
import com.fluxgate.service.HealthCheckService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.net.InetAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.UnknownHostException;
import java.util.HashMap;
import java.util.Map;

/**
 * Administrative endpoints for dynamic upstream backend management.
 * Register, re-weight, and deregister backend instances at runtime.
 */
@RestController
@RequestMapping("/fluxgate/backends")
public class BackendController {

    private final BackendRegistry backendRegistry;
    private final HealthCheckService healthCheckService;
    private final CircuitBreakerManager circuitBreakerManager;
    private final FluxGateProperties properties;

    public BackendController(BackendRegistry backendRegistry,
                             HealthCheckService healthCheckService,
                             CircuitBreakerManager circuitBreakerManager,
                             FluxGateProperties properties) {
        this.backendRegistry = backendRegistry;
        this.healthCheckService = healthCheckService;
        this.circuitBreakerManager = circuitBreakerManager;
        this.properties = properties;
    }

    /**
     * Registers a new backend URL dynamically at runtime with optional weight.
     */
    @PostMapping
    public ResponseEntity<Map<String, Object>> addBackend(@RequestBody Map<String, Object> body) {
        String url = body.get("url") != null ? body.get("url").toString() : null;
        if (url == null || url.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("error", "Field 'url' is required"));
        }
        int weight = 1;
        if (body.containsKey("weight")) {
            try {
                weight = Integer.parseInt(body.get("weight").toString());
            } catch (NumberFormatException ignored) {}
        }
        String sanitized = BackendServer.sanitizeUrl(url);
        String validationError = validateBackendUrl(sanitized);
        if (validationError != null) {
            return ResponseEntity.badRequest().body(Map.of("error", validationError));
        }
        BackendServer server = backendRegistry.registerBackend(sanitized, weight);
        healthCheckService.checkBackend(server);

        return ResponseEntity.ok(Map.of(
                "message", "Backend registered successfully",
                "backend", server
        ));
    }

    private String validateBackendUrl(String url) {
        URI uri;
        try {
            uri = new URI(url);
        } catch (URISyntaxException e) {
            return "Invalid backend URL syntax";
        }
        String scheme = uri.getScheme();
        if (scheme == null || (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme))) {
            return "Only http and https backend schemes are permitted";
        }
        String host = uri.getHost();
        if (host == null || host.isBlank()) {
            return "Backend URL must include a valid host";
        }
        if ("metadata.google.internal".equalsIgnoreCase(host) || host.toLowerCase().endsWith(".internal")) {
            return "Internal metadata hosts are not permitted";
        }

        boolean allowPrivate = properties.getSecurity() != null && properties.getSecurity().isAllowPrivateBackends();
        try {
            InetAddress[] addresses = InetAddress.getAllByName(host);
            for (InetAddress addr : addresses) {
                if (addr.isLinkLocalAddress() || addr.isMulticastAddress() || addr.isAnyLocalAddress()) {
                    return "Link-local, multicast, and wildcard backend addresses are not permitted";
                }
                if (!allowPrivate && (addr.isLoopbackAddress() || addr.isSiteLocalAddress())) {
                    return "Private and loopback backend addresses are not permitted";
                }
            }
        } catch (UnknownHostException e) {
            return "Backend host could not be resolved";
        }
        return null;
    }

    /**
     * Updates the weight of a registered backend dynamically at runtime.
     */
    @PostMapping("/weight")
    public ResponseEntity<Map<String, Object>> updateBackendWeight(@RequestBody Map<String, Object> body) {
        String url = body.get("url") != null ? body.get("url").toString() : null;
        if (url == null || url.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("error", "Field 'url' is required"));
        }
        int weight = 1;
        if (body.containsKey("weight")) {
            try {
                weight = Integer.parseInt(body.get("weight").toString());
            } catch (NumberFormatException ignored) {}
        }
        boolean updated = backendRegistry.setBackendWeight(url, weight);
        if (updated) {
            return ResponseEntity.ok(Map.of(
                    "message", "Backend weight updated successfully",
                    "url", url,
                    "weight", weight
            ));
        } else {
            return ResponseEntity.notFound().build();
        }
    }

    /**
     * Deregisters a backend instance dynamically and cleans up its resilience state.
     */
    @DeleteMapping
    public ResponseEntity<Map<String, Object>> removeBackend(@RequestParam String url) {
        if (url == null || url.isBlank()) {
            return ResponseEntity.notFound().build();
        }
        String sanitized = BackendServer.sanitizeUrl(url);
        boolean removed = backendRegistry.deregisterBackend(sanitized);
        if (removed) {
            circuitBreakerManager.removeBreaker(sanitized);
            return ResponseEntity.ok(Map.of("message", "Backend deregistered", "url", sanitized));
        } else {
            return ResponseEntity.notFound().build();
        }
    }

    /**
     * Sets a registered backend into draining mode for zero-downtime maintenance.
     */
    @PostMapping("/drain")
    public ResponseEntity<Map<String, Object>> drainBackend(@RequestParam String url) {
        if (url == null || url.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("error", "Query parameter 'url' is required"));
        }
        boolean ok = backendRegistry.setBackendDraining(url, true);
        if (ok) {
            return ResponseEntity.ok(Map.of(
                    "message", "Backend put into DRAINING mode",
                    "url", url,
                    "draining", true
            ));
        }
        return ResponseEntity.notFound().build();
    }

    /**
     * Restores a draining backend back to active routing rotation.
     */
    @PostMapping("/undrain")
    public ResponseEntity<Map<String, Object>> undrainBackend(@RequestParam String url) {
        if (url == null || url.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("error", "Query parameter 'url' is required"));
        }
        boolean ok = backendRegistry.setBackendDraining(url, false);
        if (ok) {
            return ResponseEntity.ok(Map.of(
                    "message", "Backend restored to ACTIVE routing rotation",
                    "url", url,
                    "draining", false
            ));
        }
        return ResponseEntity.notFound().build();
    }
}
