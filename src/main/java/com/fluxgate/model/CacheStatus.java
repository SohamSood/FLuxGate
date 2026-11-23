package com.fluxgate.model;

/**
 * Cache status of a proxied or throttled request.
 * Replaces scattered raw string literals ("HIT", "MISS", "BYPASS", "THROTTLED", "COALESCED")
 * with a type-safe enumeration.
 */
public enum CacheStatus {
    HIT("HIT"),
    MISS("MISS"),
    BYPASS("BYPASS"),
    THROTTLED("THROTTLED"),
    COALESCED("COALESCED");

    private final String value;

    CacheStatus(String value) {
        this.value = value;
    }

    @Override
    public String toString() {
        return value;
    }
}
