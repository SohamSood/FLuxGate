package com.fluxgate.service;

import com.fluxgate.config.FluxGateProperties;
import com.fluxgate.model.CachedResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

class ResponseCacheServiceTest {

    private ResponseCacheService cacheService;
    private FluxGateProperties properties;

    @BeforeEach
    void setUp() {
        properties = new FluxGateProperties();
        properties.getCache().setEnabled(true);
        properties.getCache().setDefaultTtlSeconds(30);
        properties.getCache().setMaxEntries(10);
        cacheService = new ResponseCacheService(properties);
    }

    @Test
    void testPutAndGetCacheHit() {
        HttpHeaders headers = new HttpHeaders();
        headers.set("Content-Type", "application/json");
        byte[] body = "{\"message\":\"hello\"}".getBytes(StandardCharsets.UTF_8);

        cacheService.put("GET:/hello", new ResponseCacheService.CacheEntry(200, headers, body, "http://localhost:8081", 0));

        Optional<CachedResponse> cachedOpt = cacheService.get("GET:/hello");
        assertTrue(cachedOpt.isPresent());

        CachedResponse cached = cachedOpt.get();
        assertEquals(200, cached.getStatusCode());
        assertArrayEquals(body, cached.getBody());
        assertEquals("http://localhost:8081", cached.getOriginBackend());
        assertEquals(1, cacheService.getHitCount());
        assertEquals(0, cacheService.getMissCount());
    }

    @Test
    void testCacheMissOnUnknownKey() {
        Optional<CachedResponse> cachedOpt = cacheService.get("GET:/nonexistent");
        assertFalse(cachedOpt.isPresent());
        assertEquals(0, cacheService.getHitCount());
        assertEquals(1, cacheService.getMissCount());
    }

    @Test
    void testCacheInvalidationByPath() {
        HttpHeaders headers = new HttpHeaders();
        byte[] body = "test".getBytes(StandardCharsets.UTF_8);

        cacheService.put("GET:/users/42", new ResponseCacheService.CacheEntry(200, headers, body, "http://backend-1", 0));
        cacheService.put("GET:/users/42?details=true", new ResponseCacheService.CacheEntry(200, headers, body, "http://backend-1", 0));
        cacheService.put("GET:/products/10", new ResponseCacheService.CacheEntry(200, headers, body, "http://backend-2", 0));

        assertEquals(3, cacheService.getEntriesCount());

        int removed = cacheService.invalidatePath("/users/42");
        assertEquals(2, removed);
        assertEquals(1, cacheService.getEntriesCount());
        assertTrue(cacheService.get("GET:/products/10").isPresent());
    }

    @Test
    void testClearPurge() {
        HttpHeaders headers = new HttpHeaders();
        cacheService.put("GET:/a", new ResponseCacheService.CacheEntry(200, headers, new byte[0], "backend", 0));
        cacheService.put("GET:/b", new ResponseCacheService.CacheEntry(200, headers, new byte[0], "backend", 0));

        assertEquals(2, cacheService.getEntriesCount());

        cacheService.clear();
        assertEquals(0, cacheService.getEntriesCount());
    }

    @Test
    void testCacheDisabledToggle() {
        cacheService.setEnabled(false);
        HttpHeaders headers = new HttpHeaders();
        cacheService.put("GET:/hello", new ResponseCacheService.CacheEntry(200, headers, new byte[0], "backend", 0));

        assertFalse(cacheService.get("GET:/hello").isPresent());
    }

    @Test
    void testStatsReporting() {
        HttpHeaders headers = new HttpHeaders();
        cacheService.put("GET:/hello", new ResponseCacheService.CacheEntry(200, headers, "{\"ok\":true}".getBytes(StandardCharsets.UTF_8), "backend", 0));

        // 1 hit, 1 miss
        cacheService.get("GET:/hello");
        cacheService.get("GET:/missing");

        Map<String, Object> stats = cacheService.getStats();
        assertTrue((Boolean) stats.get("enabled"));
        assertEquals(1L, stats.get("hitCount"));
        assertEquals(1L, stats.get("missCount"));
        assertEquals(50.0, (Double) stats.get("hitRatioPercent"));
        assertEquals(1, stats.get("entriesCount"));
    }

    @Test
    void testDoesNotCacheSetCookieOrPrivateResponses() {
        HttpHeaders setCookieHeaders = new HttpHeaders();
        setCookieHeaders.add("Set-Cookie", "session=abc123; HttpOnly");
        cacheService.put("GET:/session", new ResponseCacheService.CacheEntry(200, setCookieHeaders, "ok".getBytes(StandardCharsets.UTF_8), "backend", 0));
        assertFalse(cacheService.get("GET:/session").isPresent());

        HttpHeaders privateHeaders = new HttpHeaders();
        privateHeaders.add("Cache-Control", "private, max-age=60");
        cacheService.put("GET:/profile", new ResponseCacheService.CacheEntry(200, privateHeaders, "secret".getBytes(StandardCharsets.UTF_8), "backend", 0));
        assertFalse(cacheService.get("GET:/profile").isPresent());

        HttpHeaders noStoreHeaders = new HttpHeaders();
        noStoreHeaders.add("Cache-Control", "no-store");
        cacheService.put("GET:/token", new ResponseCacheService.CacheEntry(200, noStoreHeaders, "tok".getBytes(StandardCharsets.UTF_8), "backend", 0));
        assertFalse(cacheService.get("GET:/token").isPresent());
    }

    @Test
    void testSkipsOversizedEntryAndEnforcesTotalByteBudget() {
        FluxGateProperties p = new FluxGateProperties();
        p.getCache().setEnabled(true);
        p.getCache().setMaxEntries(100);
        p.getCache().setMaxEntrySizeBytes(50);
        p.getCache().setMaxTotalBytes(80);
        ResponseCacheService boundedCache = new ResponseCacheService(p);

        HttpHeaders headers = new HttpHeaders();
        // 60 bytes > maxEntrySizeBytes (50) -> should not be cached
        boundedCache.put("GET:/too-big", new ResponseCacheService.CacheEntry(200, headers, new byte[60], "backend", 0));
        assertFalse(boundedCache.get("GET:/too-big").isPresent());

        // Add two 45-byte entries (total 90 > 80) -> eviction keeps total bytes <= 80
        boundedCache.put("GET:/a", new ResponseCacheService.CacheEntry(200, headers, new byte[45], "backend", 0));
        boundedCache.put("GET:/b", new ResponseCacheService.CacheEntry(200, headers, new byte[45], "backend", 0));

        long totalBytes = (Long) boundedCache.getStats().get("currentTotalBytes");
        assertTrue(totalBytes <= 80, "Total cached bytes should not exceed maxTotalBytes");
        assertEquals(1, boundedCache.getEntriesCount());
    }
}

