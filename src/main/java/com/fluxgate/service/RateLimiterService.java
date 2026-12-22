package com.fluxgate.service;

import com.fluxgate.config.FluxGateProperties;
import com.fluxgate.model.RateLimitResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Thread-safe Token-Bucket Rate Limiter providing per-IP and global ingress traffic throttling.
 * Shields backend clusters from DDoS spikes, scraper bursts, and runaway microservice loops.
 */
@Service
public class RateLimiterService {

    private static final Logger log = LoggerFactory.getLogger(RateLimiterService.class);

    private final AtomicBoolean enabled = new AtomicBoolean(true);
    private final AtomicInteger capacity = new AtomicInteger(60);
    private final AtomicInteger refillRatePerMinute = new AtomicInteger(60);
    private final AtomicInteger globalCapacity = new AtomicInteger(5000);
    private final AtomicInteger globalRefillRatePerMinute = new AtomicInteger(30000);
    private final AtomicInteger maxTrackedIps = new AtomicInteger(50000);

    private final AtomicLong totalAllowedRequests = new AtomicLong(0);
    private final AtomicLong totalBlockedRequests = new AtomicLong(0);

    private final Map<String, TokenBucket> ipBuckets = new ConcurrentHashMap<>();
    private volatile TokenBucket globalBucket;

    // Idle buckets older than this TTL are evicted to prevent unbounded memory growth
    // under high client-IP cardinality.
    private static final long BUCKET_IDLE_TTL_SECONDS = 300;
    private static final int EVICTION_CHECK_INTERVAL = 64;

    private final AtomicLong evictionCounter = new AtomicLong(0);

    public RateLimiterService(FluxGateProperties properties) {
        if (properties.getRateLimit() != null) {
            this.enabled.set(properties.getRateLimit().isEnabled());
            this.capacity.set(Math.max(1, properties.getRateLimit().getCapacity()));
            this.refillRatePerMinute.set(Math.max(1, properties.getRateLimit().getRefillRatePerMinute()));
            this.globalCapacity.set(Math.max(0, properties.getRateLimit().getGlobalCapacity()));
            this.globalRefillRatePerMinute.set(Math.max(0, properties.getRateLimit().getGlobalRefillRatePerMinute()));
            this.maxTrackedIps.set(Math.max(10, properties.getRateLimit().getMaxTrackedIps()));
        }
        this.globalBucket = new TokenBucket(Math.max(1, globalCapacity.get()));
        log.info("[RATE-LIMITER] Initialized: enabled={}, capacity={}, refillRatePerMinute={}, globalCapacity={}, maxTrackedIps={}, bucketIdleTtlSeconds={}",
                enabled.get(), capacity.get(), refillRatePerMinute.get(), globalCapacity.get(), maxTrackedIps.get(), BUCKET_IDLE_TTL_SECONDS);
    }

    /**
     * Evaluates whether an incoming client request is permitted under token bucket rules.
     *
     * @param clientIp Client IP address (from X-Forwarded-For or socket remoteAddr)
     * @return RateLimitResult indicating pass/fail status and token telemetry
     */
    public RateLimitResult tryConsume(String clientIp) {
        String key = (clientIp != null && !clientIp.isBlank()) ? clientIp.trim() : "anonymous";

        if (!enabled.get()) {
            totalAllowedRequests.incrementAndGet();
            return new RateLimitResult(true, capacity.get(), capacity.get(), 0, key);
        }

        // Global rate limit protects against distributed multi-IP floods
        int gCap = globalCapacity.get();
        int gRefill = globalRefillRatePerMinute.get();
        if (gCap > 0 && gRefill > 0) {
            double gRefillPerSec = (double) gRefill / 60.0;
            double gRefillPerNano = gRefillPerSec / 1_000_000_000.0;
            if (!globalBucket.tryConsume(1.0, gCap, gRefillPerNano)) {
                totalBlockedRequests.incrementAndGet();
                long resetSeconds = Math.max(1, (long) Math.ceil(Math.max(0.0, 1.0 - globalBucket.getTokens()) / gRefillPerSec));
                log.warn("[GLOBAL RATE-LIMIT EXCEEDED] Global capacity={} Refill={}/min exceeded by IP={}",
                        gCap, gRefill, key);
                return new RateLimitResult(false, 0, gCap, resetSeconds, key);
            }
        }

        int currentCapacity = capacity.get();
        double refillRatePerSec = (double) refillRatePerMinute.get() / 60.0;
        double refillRatePerNano = refillRatePerSec / 1_000_000_000.0;

        if (!ipBuckets.containsKey(key) && ipBuckets.size() >= maxTrackedIps.get()) {
            evictToBound();
        }

        TokenBucket bucket = ipBuckets.computeIfAbsent(key, k -> new TokenBucket(currentCapacity));
        boolean consumed = bucket.tryConsume(1.0, currentCapacity, refillRatePerNano);

        if (consumed) {
            totalAllowedRequests.incrementAndGet();
            long remaining = Math.max(0, (long) bucket.getTokens());
            evictIdleBucketsIfNeeded();
            return new RateLimitResult(true, remaining, currentCapacity, 0, key);
        } else {
            totalBlockedRequests.incrementAndGet();
            // Calculate the actual time until the client can retry: time to refill
            // enough tokens for a single request, based on currently available tokens.
            double availableTokens = bucket.getTokens();
            double tokensNeeded = Math.max(0.0, 1.0 - availableTokens);
            long resetSeconds;
            if (refillRatePerSec <= 0.0) {
                // Defensive: non-positive refill rate means the bucket never refills.
                resetSeconds = Integer.MAX_VALUE;
            } else {
                resetSeconds = Math.max(1, (long) Math.ceil(tokensNeeded / refillRatePerSec));
            }
            log.warn("[RATE-LIMIT EXCEEDED] IP={} rejected. Capacity={} Refill={}/min availableTokens={} resetSeconds={}",
                    key, currentCapacity, refillRatePerMinute.get(), availableTokens, resetSeconds);
            evictIdleBucketsIfNeeded();
            return new RateLimitResult(false, 0, currentCapacity, resetSeconds, key);
        }
    }

    /**
     * Lazily evicts idle rate-limit buckets on a cadence so the map cannot grow without
     * bound under high client-IP cardinality. Buckets idle longer than
     * {@link #BUCKET_IDLE_TTL_SECONDS} are removed.
     */
    private void evictIdleBucketsIfNeeded() {
        if (evictionCounter.incrementAndGet() % EVICTION_CHECK_INTERVAL != 0) {
            return;
        }
        long cutoffNanos = System.nanoTime() - TimeUnit.SECONDS.toNanos(BUCKET_IDLE_TTL_SECONDS);
        evictIdleBuckets(cutoffNanos);
    }

    /**
     * Removes all buckets whose last access is older than {@code cutoffNanos}.
     * Package-visible for testing eviction behavior without waiting on real time.
     */
    void evictIdleBuckets(long cutoffNanos) {
        ipBuckets.entrySet().removeIf(entry -> entry.getValue().getLastAccessNanos() < cutoffNanos);
    }

    /**
     * Bounds {@code ipBuckets} to {@code maxTrackedIps} under high-cardinality IP floods
     * by first evicting idle buckets and then removing oldest/excess entries if still full.
     */
    private void evictToBound() {
        long cutoffNanos = System.nanoTime() - TimeUnit.SECONDS.toNanos(BUCKET_IDLE_TTL_SECONDS);
        evictIdleBuckets(cutoffNanos);
        int cap = maxTrackedIps.get();
        if (ipBuckets.size() < cap) {
            return;
        }
        int toRemove = Math.max(1, cap / 10);
        var it = ipBuckets.keySet().iterator();
        while (it.hasNext() && toRemove > 0) {
            it.next();
            it.remove();
            toRemove--;
        }
    }

    public boolean isEnabled() {
        return enabled.get();
    }

    public void setEnabled(boolean value) {
        this.enabled.set(value);
        log.info("[RATE-LIMITER] Rate limiter enabled state set to: {}", value);
    }

    public int getCapacity() {
        return capacity.get();
    }

    public void setCapacity(int newCapacity) {
        this.capacity.set(Math.max(1, newCapacity));
        log.info("[RATE-LIMITER] Burst capacity updated to: {}", this.capacity.get());
    }

    public int getRefillRatePerMinute() {
        return refillRatePerMinute.get();
    }

    public void setRefillRatePerMinute(int newRefillRate) {
        this.refillRatePerMinute.set(Math.max(1, newRefillRate));
        log.info("[RATE-LIMITER] Refill rate updated to: {}/min", this.refillRatePerMinute.get());
    }

    public long getTotalAllowedRequests() {
        return totalAllowedRequests.get();
    }

    public long getTotalBlockedRequests() {
        return totalBlockedRequests.get();
    }

    public int getTrackedIpCount() {
        return ipBuckets.size();
    }

    public void resetBuckets() {
        ipBuckets.clear();
        log.info("[RATE-LIMITER] Cleared all active client IP buckets");
    }

    /**
     * Individual Token Bucket tracking refill and token consumption for one client IP.
     */
    private static class TokenBucket {
        private double tokens;
        private long lastRefillNanos;
        private volatile long lastAccessNanos;

        public TokenBucket(int initialCapacity) {
            long now = System.nanoTime();
            this.tokens = initialCapacity;
            this.lastRefillNanos = now;
            this.lastAccessNanos = now;
        }

        public synchronized boolean tryConsume(double cost, int maxCapacity, double refillRatePerNano) {
            long now = System.nanoTime();
            long elapsedNanos = now - lastRefillNanos;
            if (elapsedNanos > 0) {
                double delta = elapsedNanos * refillRatePerNano;
                tokens = Math.min(maxCapacity, tokens + delta);
                lastRefillNanos = now;
            }

            if (tokens >= cost) {
                tokens -= cost;
                lastAccessNanos = now;
                return true;
            }
            lastAccessNanos = now;
            return false;
        }

        public synchronized double getTokens() {
            return tokens;
        }

        public long getLastAccessNanos() {
            return lastAccessNanos;
        }
    }
}

