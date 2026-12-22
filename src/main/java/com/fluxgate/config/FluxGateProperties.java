package com.fluxgate.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.ArrayList;
import java.util.List;

/**
 * Configuration properties for FluxGate reverse proxy and load balancer.
 */
@ConfigurationProperties(prefix = "fluxgate")
public class FluxGateProperties {

    /**
     * List of backend URLs (e.g. "http://localhost:8081", "http://localhost:8082").
     */
    private List<String> backends = new ArrayList<>(List.of(
            "http://localhost:8081",
            "http://localhost:8082",
            "http://localhost:8083"
    ));

    private HealthCheck healthCheck = new HealthCheck();
    private Proxy proxy = new Proxy();
    private DemoBackends demoBackends = new DemoBackends();
    private RateLimit rateLimit = new RateLimit();
    private Cache cache = new Cache();
    private CircuitBreaker circuitBreaker = new CircuitBreaker();
    private Coalescing coalescing = new Coalescing();
    private Security security = new Security();
    private Affinity affinity = new Affinity();

    public List<String> getBackends() {
        return backends;
    }

    public void setBackends(List<String> backends) {
        this.backends = backends;
    }

    public HealthCheck getHealthCheck() {
        return healthCheck;
    }

    public void setHealthCheck(HealthCheck healthCheck) {
        this.healthCheck = healthCheck;
    }

    public Proxy getProxy() {
        return proxy;
    }

    public void setProxy(Proxy proxy) {
        this.proxy = proxy;
    }

    public DemoBackends getDemoBackends() {
        return demoBackends;
    }

    public void setDemoBackends(DemoBackends demoBackends) {
        this.demoBackends = demoBackends;
    }

    public RateLimit getRateLimit() {
        return rateLimit;
    }

    public void setRateLimit(RateLimit rateLimit) {
        this.rateLimit = rateLimit;
    }

    public Cache getCache() {
        return cache;
    }

    public void setCache(Cache cache) {
        this.cache = cache;
    }

    public CircuitBreaker getCircuitBreaker() {
        return circuitBreaker;
    }

    public void setCircuitBreaker(CircuitBreaker circuitBreaker) {
        this.circuitBreaker = circuitBreaker;
    }

    public Coalescing getCoalescing() {
        return coalescing;
    }

    public void setCoalescing(Coalescing coalescing) {
        this.coalescing = coalescing;
    }

    public Security getSecurity() {
        return security;
    }

    public void setSecurity(Security security) {
        this.security = security;
    }

    public Affinity getAffinity() {
        return affinity;
    }

    public void setAffinity(Affinity affinity) {
        this.affinity = affinity;
    }

    public static class DemoBackends {
        private boolean enabled = true;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }
    }

    public static class HealthCheck {
        private boolean enabled = true;
        private long intervalMs = 10000;
        private int timeoutMs = 2000;
        private String healthPath = "/health";

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public long getIntervalMs() {
            return intervalMs;
        }

        public void setIntervalMs(long intervalMs) {
            this.intervalMs = intervalMs;
        }

        public int getTimeoutMs() {
            return timeoutMs;
        }

        public void setTimeoutMs(int timeoutMs) {
            this.timeoutMs = timeoutMs;
        }

        public String getHealthPath() {
            return healthPath;
        }

        public void setHealthPath(String healthPath) {
            this.healthPath = healthPath;
        }
    }

    public static class Proxy {
        private int connectTimeoutMs = 3000;
        private int readTimeoutMs = 10000;
        private int maxResponseSizeBytes = 10 * 1024 * 1024; // 10MB default buffer limit to prevent OOM
        private int maxRequestSizeBytes = 10 * 1024 * 1024; // 10MB default incoming request body limit
        private int maxConcurrentRequests = 2000; // Concurrency bulkhead limit (0 = unlimited)

        public int getConnectTimeoutMs() {
            return connectTimeoutMs;
        }

        public void setConnectTimeoutMs(int connectTimeoutMs) {
            this.connectTimeoutMs = connectTimeoutMs;
        }

        public int getReadTimeoutMs() {
            return readTimeoutMs;
        }

        public void setReadTimeoutMs(int readTimeoutMs) {
            this.readTimeoutMs = readTimeoutMs;
        }

        public int getMaxResponseSizeBytes() {
            return maxResponseSizeBytes;
        }

        public void setMaxResponseSizeBytes(int maxResponseSizeBytes) {
            this.maxResponseSizeBytes = maxResponseSizeBytes;
        }

        public int getMaxRequestSizeBytes() {
            return maxRequestSizeBytes;
        }

        public void setMaxRequestSizeBytes(int maxRequestSizeBytes) {
            this.maxRequestSizeBytes = maxRequestSizeBytes;
        }

        public int getMaxConcurrentRequests() {
            return maxConcurrentRequests;
        }

        public void setMaxConcurrentRequests(int maxConcurrentRequests) {
            this.maxConcurrentRequests = maxConcurrentRequests;
        }
    }

    public static class RateLimit {
        private boolean enabled = true;
        private int capacity = 60;
        private int refillRatePerMinute = 60;
        private int globalCapacity = 5000;
        private int globalRefillRatePerMinute = 30000;
        private int maxTrackedIps = 50000;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public int getCapacity() {
            return capacity;
        }

        public void setCapacity(int capacity) {
            this.capacity = capacity;
        }

        public int getRefillRatePerMinute() {
            return refillRatePerMinute;
        }

        public void setRefillRatePerMinute(int refillRatePerMinute) {
            this.refillRatePerMinute = refillRatePerMinute;
        }

        public int getGlobalCapacity() {
            return globalCapacity;
        }

        public void setGlobalCapacity(int globalCapacity) {
            this.globalCapacity = globalCapacity;
        }

        public int getGlobalRefillRatePerMinute() {
            return globalRefillRatePerMinute;
        }

        public void setGlobalRefillRatePerMinute(int globalRefillRatePerMinute) {
            this.globalRefillRatePerMinute = globalRefillRatePerMinute;
        }

        public int getMaxTrackedIps() {
            return maxTrackedIps;
        }

        public void setMaxTrackedIps(int maxTrackedIps) {
            this.maxTrackedIps = maxTrackedIps;
        }
    }

    public static class Cache {
        private boolean enabled = true;
        private int defaultTtlSeconds = 30;
        private int maxEntries = 500;
        private int maxEntrySizeBytes = 512 * 1024; // 512KB per cached entry
        private long maxTotalBytes = 50L * 1024 * 1024; // 50MB total edge cache budget

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public int getDefaultTtlSeconds() {
            return defaultTtlSeconds;
        }

        public void setDefaultTtlSeconds(int defaultTtlSeconds) {
            this.defaultTtlSeconds = defaultTtlSeconds;
        }

        public int getMaxEntries() {
            return maxEntries;
        }

        public void setMaxEntries(int maxEntries) {
            this.maxEntries = maxEntries;
        }

        public int getMaxEntrySizeBytes() {
            return maxEntrySizeBytes;
        }

        public void setMaxEntrySizeBytes(int maxEntrySizeBytes) {
            this.maxEntrySizeBytes = maxEntrySizeBytes;
        }

        public long getMaxTotalBytes() {
            return maxTotalBytes;
        }

        public void setMaxTotalBytes(long maxTotalBytes) {
            this.maxTotalBytes = maxTotalBytes;
        }
    }

    public static class CircuitBreaker {
        private boolean enabled = true;
        private int failureThreshold = 3;
        private long recoveryTimeoutSeconds = 15;
        private int halfOpenTrialRequests = 2;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public int getFailureThreshold() {
            return failureThreshold;
        }

        public void setFailureThreshold(int failureThreshold) {
            this.failureThreshold = failureThreshold;
        }

        public long getRecoveryTimeoutSeconds() {
            return recoveryTimeoutSeconds;
        }

        public void setRecoveryTimeoutSeconds(long recoveryTimeoutSeconds) {
            this.recoveryTimeoutSeconds = recoveryTimeoutSeconds;
        }

        public int getHalfOpenTrialRequests() {
            return halfOpenTrialRequests;
        }

        public void setHalfOpenTrialRequests(int halfOpenTrialRequests) {
            this.halfOpenTrialRequests = halfOpenTrialRequests;
        }
    }

    public static class Coalescing {
        private boolean enabled = true;
        private long timeoutMs = 10000;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public long getTimeoutMs() {
            return timeoutMs;
        }

        public void setTimeoutMs(long timeoutMs) {
            this.timeoutMs = timeoutMs;
        }
    }

    public static class Security {
        private boolean enabled = true;
        private List<String> blockedIps = new ArrayList<>();
        private List<String> allowedIps = new ArrayList<>();
        /**
         * Trusted proxy addresses or CIDR ranges (e.g. "10.0.0.0/8", "192.168.1.100").
         * When empty, X-Forwarded-For is never trusted and the direct remote address is used.
         */
        private List<String> trustedProxies = new ArrayList<>();

        /**
         * Admin authentication token for management endpoints (/fluxgate/*).
         * When set, all management operations require the {@code X-Admin-Token} header.
         * Configure via the {@code FLUXGATE_ADMIN_TOKEN} environment variable.
         * Never hardcode a value here.
         */
        private String adminToken;
        private boolean allowPrivateBackends = false;
        private boolean exposeBackendTopology = true;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public List<String> getBlockedIps() {
            return blockedIps;
        }

        public void setBlockedIps(List<String> blockedIps) {
            this.blockedIps = blockedIps;
        }

        public List<String> getAllowedIps() {
            return allowedIps;
        }

        public void setAllowedIps(List<String> allowedIps) {
            this.allowedIps = allowedIps;
        }

        public List<String> getTrustedProxies() {
            return trustedProxies;
        }

        public void setTrustedProxies(List<String> trustedProxies) {
            this.trustedProxies = trustedProxies != null ? trustedProxies : new ArrayList<>();
        }

        public String getAdminToken() {
            return adminToken;
        }

        public void setAdminToken(String adminToken) {
            this.adminToken = adminToken;
        }

        public boolean isAllowPrivateBackends() {
            return allowPrivateBackends;
        }

        public void setAllowPrivateBackends(boolean allowPrivateBackends) {
            this.allowPrivateBackends = allowPrivateBackends;
        }

        public boolean isExposeBackendTopology() {
            return exposeBackendTopology;
        }

        public void setExposeBackendTopology(boolean exposeBackendTopology) {
            this.exposeBackendTopology = exposeBackendTopology;
        }
    }

    public static class Affinity {
        private boolean enabled = false;
        private String cookieName = "FLUXGATE_AFFINITY";
        private int maxAgeSeconds = 86400;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public String getCookieName() {
            return cookieName;
        }

        public void setCookieName(String cookieName) {
            this.cookieName = cookieName;
        }

        public int getMaxAgeSeconds() {
            return maxAgeSeconds;
        }

        public void setMaxAgeSeconds(int maxAgeSeconds) {
            this.maxAgeSeconds = maxAgeSeconds;
        }
    }
}
