package com.fluxgate.strategy;

import com.fluxgate.model.BackendServer;
import org.springframework.stereotype.Component;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Enterprise Smooth Weighted Round Robin Load Balancing Strategy.
 *
 * Implements NGINX's smooth weighted round robin algorithm to distribute traffic
 * proportionally across heterogeneous backend servers according to their configured weights.
 * Prevents clustering or burstiness on high-weight servers by interleaving requests smoothly.
 *
 * Uses a ReentrantLock instead of coarse method-level synchronization to prevent carrier thread
 * pinning under Java 21 Virtual Threads and ensure fair, non-blocking dispatch under high load.
 */
@Component
public class WeightedRoundRobinStrategy implements LoadBalancingStrategy {

    public static final String NAME = "WEIGHTED_ROUND_ROBIN";

    // Dynamic current weights per backend URL
    private final Map<String, AtomicInteger> currentWeights = new ConcurrentHashMap<>();
    private final ReentrantLock selectionLock = new ReentrantLock();

    @Override
    public Optional<BackendServer> select(List<BackendServer> backends) {
        if (backends == null || backends.isEmpty()) {
            return Optional.empty();
        }

        if (backends.size() == 1) {
            return Optional.of(backends.get(0));
        }

        selectionLock.lock();
        try {
            int totalWeight = 0;
            BackendServer bestServer = null;
            int maxCurrentWeight = Integer.MIN_VALUE;

            // 1. Add each server's configured weight to its current weight
            for (BackendServer backend : backends) {
                int weight = Math.max(1, backend.getWeight());
                totalWeight += weight;

                AtomicInteger cw = currentWeights.computeIfAbsent(backend.getUrl(), k -> new AtomicInteger(0));
                int updatedCw = cw.addAndGet(weight);

                if (bestServer == null || updatedCw > maxCurrentWeight) {
                    maxCurrentWeight = updatedCw;
                    bestServer = backend;
                }
            }

            // 2. Subtract total weight from the chosen server's current weight
            // Prune weight state for backends that are no longer in the active pool.
            // This bounds currentWeights to the currently registered backends and prevents
            // unbounded memory growth under backend churn (register/deregister cycles).
            pruneStaleWeights(backends);

            if (bestServer != null) {
                AtomicInteger bestCw = currentWeights.get(bestServer.getUrl());
                if (bestCw != null) {
                    bestCw.addAndGet(-totalWeight);
                }
                return Optional.of(bestServer);
            }

            return Optional.of(backends.get(0));
        } finally {
            selectionLock.unlock();
        }
    }

    /**
     * Removes current-weight entries for backends that are not present in the supplied pool.
     * Called on every selection so deregistered backends do not leave stale state behind.
     */
    private void pruneStaleWeights(List<BackendServer> backends) {
        Set<String> activeUrls = new HashSet<>(backends.size());
        for (BackendServer backend : backends) {
            activeUrls.add(backend.getUrl());
        }
        currentWeights.keySet().removeIf(url -> !activeUrls.contains(url));
    }

    @Override
    public String getName() {
        return NAME;
    }

    public synchronized void reset() {
        currentWeights.clear();
    }
}
