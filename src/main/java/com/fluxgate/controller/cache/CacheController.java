package com.fluxgate.controller.cache;

import com.fluxgate.service.ResponseCacheService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.HashMap;
import java.util.Map;

/**
 * Administrative endpoints for the high-speed edge response cache.
 * Inspect hit/miss telemetry, tune TTL and capacity, or purge cached entries.
 */
@RestController
@RequestMapping("/fluxgate/cache")
public class CacheController {

    private final ResponseCacheService responseCacheService;

    public CacheController(ResponseCacheService responseCacheService) {
        this.responseCacheService = responseCacheService;
    }

    /**
     * Returns edge response cache statistics and telemetry.
     */
    @GetMapping
    public ResponseEntity<Map<String, Object>> getCacheStats() {
        return ResponseEntity.ok(responseCacheService.getStats());
    }

    /**
     * Updates edge response cache configuration dynamically.
     */
    @PostMapping
    public ResponseEntity<Map<String, Object>> updateCacheConfig(
            @RequestParam(required = false) Boolean enabled,
            @RequestParam(required = false) Integer defaultTtlSeconds,
            @RequestParam(required = false) Integer maxEntries) {

        if (enabled != null) {
            responseCacheService.setEnabled(enabled);
        }
        if (defaultTtlSeconds != null) {
            responseCacheService.setDefaultTtlSeconds(defaultTtlSeconds);
        }
        if (maxEntries != null) {
            responseCacheService.setMaxEntries(maxEntries);
        }

        Map<String, Object> res = new HashMap<>(responseCacheService.getStats());
        res.put("message", "Edge cache configuration updated successfully");
        return ResponseEntity.ok(res);
    }

    /**
     * Purges all or targeted entries from edge response cache.
     */
    @DeleteMapping
    public ResponseEntity<Map<String, Object>> purgeCache(
            @RequestParam(required = false) String key,
            @RequestParam(required = false) String path) {

        if (key != null && !key.isBlank()) {
            boolean removed = responseCacheService.invalidate(key);
            return ResponseEntity.ok(Map.of(
                    "message", removed ? "Key invalidated from cache" : "Key not found in cache",
                    "key", key,
                    "removed", removed
            ));
        } else if (path != null && !path.isBlank()) {
            int removed = responseCacheService.invalidatePath(path);
            return ResponseEntity.ok(Map.of(
                    "message", "Path invalidated from cache",
                    "path", path,
                    "removedCount", removed
            ));
        } else {
            int before = responseCacheService.getEntriesCount();
            responseCacheService.clear();
            return ResponseEntity.ok(Map.of(
                    "message", "Edge cache purged successfully",
                    "purgedEntries", before
            ));
        }
    }
}
