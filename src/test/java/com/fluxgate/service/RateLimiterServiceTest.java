package com.fluxgate.service;

import com.fluxgate.config.FluxGateProperties;
import com.fluxgate.model.RateLimitResult;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class RateLimiterServiceTest {

    private FluxGateProperties properties;
    private RateLimiterService rateLimiterService;

    @BeforeEach
    void setUp() {
        properties = new FluxGateProperties();
        properties.getRateLimit().setEnabled(true);
        properties.getRateLimit().setCapacity(3);
        properties.getRateLimit().setRefillRatePerMinute(60);
        rateLimiterService = new RateLimiterService(properties);
    }

    @Test
    void testTokenConsumptionAndThrottling() {
        String clientIp = "192.168.1.100";

        // First 3 requests should be allowed
        RateLimitResult r1 = rateLimiterService.tryConsume(clientIp);
        assertTrue(r1.isAllowed());
        assertEquals(2, r1.getRemainingTokens());

        RateLimitResult r2 = rateLimiterService.tryConsume(clientIp);
        assertTrue(r2.isAllowed());
        assertEquals(1, r2.getRemainingTokens());

        RateLimitResult r3 = rateLimiterService.tryConsume(clientIp);
        assertTrue(r3.isAllowed());
        assertEquals(0, r3.getRemainingTokens());

        // 4th request must be throttled (429)
        RateLimitResult r4 = rateLimiterService.tryConsume(clientIp);
        assertFalse(r4.isAllowed());
        assertEquals(0, r4.getRemainingTokens());
        assertTrue(r4.getResetSeconds() >= 1);
        assertEquals(1, rateLimiterService.getTotalBlockedRequests());
    }

    @Test
    void testIndependentBucketsPerIp() {
        String ip1 = "10.0.0.1";
        String ip2 = "10.0.0.2";

        // Exhaust IP1's bucket
        rateLimiterService.tryConsume(ip1);
        rateLimiterService.tryConsume(ip1);
        rateLimiterService.tryConsume(ip1);
        assertFalse(rateLimiterService.tryConsume(ip1).isAllowed());

        // IP2 should still have full capacity
        RateLimitResult r2 = rateLimiterService.tryConsume(ip2);
        assertTrue(r2.isAllowed());
        assertEquals(2, r2.getRemainingTokens());
        assertEquals(2, rateLimiterService.getTrackedIpCount());
    }

    @Test
    void testDisabledRateLimiterAllowsAll() {
        rateLimiterService.setEnabled(false);

        for (int i = 0; i < 10; i++) {
            RateLimitResult res = rateLimiterService.tryConsume("1.1.1.1");
            assertTrue(res.isAllowed());
        }
        assertEquals(0, rateLimiterService.getTotalBlockedRequests());
    }

    @Test
    void testResetSecondsWhenBucketEmpty() {
        // capacity=3, refill=60/min => 1 token/sec. After exhausting 3 tokens, need 1 sec for 1 token.
        FluxGateProperties p = new FluxGateProperties();
        p.getRateLimit().setEnabled(true);
        p.getRateLimit().setCapacity(3);
        p.getRateLimit().setRefillRatePerMinute(60);
        RateLimiterService s = new RateLimiterService(p);

        String ip = "10.0.0.1";
        s.tryConsume(ip);
        s.tryConsume(ip);
        s.tryConsume(ip);

        RateLimitResult rejected = s.tryConsume(ip);
        assertFalse(rejected.isAllowed());
        assertEquals(0, rejected.getRemainingTokens());
        assertEquals(1, rejected.getResetSeconds());
    }

    @Test
    void testResetSecondsScalesWithRefillRate() {
        String ip = "10.0.0.2";

        // refill=120/min => 2 tokens/sec. Need 1 token => 0.5 sec => ceil = 1.
        FluxGateProperties pFast = new FluxGateProperties();
        pFast.getRateLimit().setEnabled(true);
        pFast.getRateLimit().setCapacity(3);
        pFast.getRateLimit().setRefillRatePerMinute(120);
        RateLimiterService sFast = new RateLimiterService(pFast);
        sFast.tryConsume(ip);
        sFast.tryConsume(ip);
        sFast.tryConsume(ip);
        assertEquals(1, sFast.tryConsume(ip).getResetSeconds());

        // refill=30/min => 0.5 tokens/sec. Need 1 token => 2 sec => ceil = 2.
        FluxGateProperties pSlow = new FluxGateProperties();
        pSlow.getRateLimit().setEnabled(true);
        pSlow.getRateLimit().setCapacity(3);
        pSlow.getRateLimit().setRefillRatePerMinute(30);
        RateLimiterService sSlow = new RateLimiterService(pSlow);
        sSlow.tryConsume(ip);
        sSlow.tryConsume(ip);
        sSlow.tryConsume(ip);
        assertEquals(2, sSlow.tryConsume(ip).getResetSeconds());
    }

    @Test
    void testResetSecondsNeverZero() {
        FluxGateProperties p = new FluxGateProperties();
        p.getRateLimit().setEnabled(true);
        p.getRateLimit().setCapacity(1);
        p.getRateLimit().setRefillRatePerMinute(600); // 10 tokens/sec
        RateLimiterService s = new RateLimiterService(p);

        String ip = "10.0.0.3";
        s.tryConsume(ip); // exhaust the single token

        RateLimitResult rejected = s.tryConsume(ip);
        assertFalse(rejected.isAllowed());
        assertTrue(rejected.getResetSeconds() >= 1);
    }

    @Test
    void testResetSecondsWithLargeCapacity() {
        FluxGateProperties p = new FluxGateProperties();
        p.getRateLimit().setEnabled(true);
        p.getRateLimit().setCapacity(100);
        p.getRateLimit().setRefillRatePerMinute(600); // 10 tokens/sec
        RateLimiterService s = new RateLimiterService(p);

        String ip = "10.0.0.4";
        for (int i = 0; i < 100; i++) {
            assertTrue(s.tryConsume(ip).isAllowed());
        }

        RateLimitResult rejected = s.tryConsume(ip);
        assertFalse(rejected.isAllowed());
        // Need 1 token at 10 tokens/sec => 0.1 sec => ceil = 1.
        assertEquals(1, rejected.getResetSeconds());
    }

    @Test
    void testIdleBucketEvictionRemovesStaleBuckets() {
        String ip1 = "10.0.0.1";
        String ip2 = "10.0.0.2";
        rateLimiterService.tryConsume(ip1);
        rateLimiterService.tryConsume(ip2);
        assertEquals(2, rateLimiterService.getTrackedIpCount());

        // Evict every bucket (cutoff in the future: every lastAccessNanos is older).
        long futureCutoff = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
        rateLimiterService.evictIdleBuckets(futureCutoff);

        assertEquals(0, rateLimiterService.getTrackedIpCount());
    }

    @Test
    void testIdleBucketEvictionRetainsRecentlyUsedBuckets() {
        String ip1 = "10.0.0.1";
        String ip2 = "10.0.0.2";
        rateLimiterService.tryConsume(ip1);
        rateLimiterService.tryConsume(ip2);
        assertEquals(2, rateLimiterService.getTrackedIpCount());

        // Evict nothing (cutoff in the distant past: no lastAccessNanos is older).
        long pastCutoff = 0L;
        rateLimiterService.evictIdleBuckets(pastCutoff);

        assertEquals(2, rateLimiterService.getTrackedIpCount());
    }

    @Test
    void testEvictionIsLazyAndBoundedByCadence() {
        // Verify the counter cadence does not break normal operation and the map
        // stays consistent under repeated consumes.
        String ip = "10.0.0.3";
        for (int i = 0; i < 200; i++) {
            rateLimiterService.tryConsume(ip);
        }
        assertEquals(1, rateLimiterService.getTrackedIpCount());
    }

    @Test
    void testGlobalRateLimitProtectsAcrossDistinctIps() {
        FluxGateProperties p = new FluxGateProperties();
        p.getRateLimit().setEnabled(true);
        p.getRateLimit().setCapacity(10);
        p.getRateLimit().setRefillRatePerMinute(60);
        p.getRateLimit().setGlobalCapacity(3);
        p.getRateLimit().setGlobalRefillRatePerMinute(60);
        RateLimiterService s = new RateLimiterService(p);

        assertTrue(s.tryConsume("10.0.1.1").isAllowed());
        assertTrue(s.tryConsume("10.0.1.2").isAllowed());
        assertTrue(s.tryConsume("10.0.1.3").isAllowed());

        // 4th request from a brand new IP must still be rejected by global limit
        RateLimitResult r4 = s.tryConsume("10.0.1.4");
        assertFalse(r4.isAllowed());
        assertEquals(1, s.getTotalBlockedRequests());
    }

    @Test
    void testTrackedIpsBoundedByMaxTrackedIps() {
        FluxGateProperties p = new FluxGateProperties();
        p.getRateLimit().setEnabled(true);
        p.getRateLimit().setCapacity(5);
        p.getRateLimit().setGlobalCapacity(0);
        p.getRateLimit().setMaxTrackedIps(10);
        RateLimiterService s = new RateLimiterService(p);

        for (int i = 0; i < 25; i++) {
            s.tryConsume("192.168.10." + i);
        }
        assertTrue(s.getTrackedIpCount() <= 10, "Tracked IP count should stay bounded");
    }
}

