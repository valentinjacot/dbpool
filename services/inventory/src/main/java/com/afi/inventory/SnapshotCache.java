package com.afi.inventory;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Memory-leak scenario (independent of the orders pool overload).
 *
 * Models a classic real-world leak: a "per-request snapshot cache" that
 * stores a copy of every inventory response under a unique key and is
 * never evicted. Long-lived, ever-growing map = exactly what AppD's
 * Automatic Leak Detection / Object Instance Tracking looks for.
 *
 * OFF by default, so the pool-overload demo is unchanged. Switched at
 * runtime via /api/inventory/admin/leak/* (see LeakAdminController), or
 * at startup via LEAK_ENABLED=true.
 *
 * Safety cap (LEAK_MAX_MB, 0 = unlimited): once reached, the cache stops
 * growing, so the JVM sits in heavy-GC territory (slow, visibly degraded)
 * instead of dying with OutOfMemoryError mid-demo.
 */
@Component
public class SnapshotCache {

    private static final Logger log = LoggerFactory.getLogger(SnapshotCache.class);

    private final Map<String, byte[]> snapshots = new ConcurrentHashMap<>();
    private final AtomicBoolean enabled;
    private final AtomicInteger kbPerRequest;
    private final AtomicLong maxBytes;
    private final AtomicLong retainedBytes = new AtomicLong();
    private final AtomicBoolean capLogged = new AtomicBoolean();

    public SnapshotCache(MeterRegistry registry,
                         @Value("${leak.enabled:false}") boolean enabled,
                         @Value("${leak.kb-per-request:64}") int kbPerRequest,
                         @Value("${leak.max-mb:150}") long maxMb) {
        this.enabled = new AtomicBoolean(enabled);
        this.kbPerRequest = new AtomicInteger(kbPerRequest);
        this.maxBytes = new AtomicLong(maxMb * 1024 * 1024);

        Gauge.builder("inventory.leak.retained.bytes", retainedBytes, AtomicLong::get)
                .description("Bytes held by the never-evicted snapshot cache (leak scenario)")
                .baseUnit("bytes")
                .register(registry);
        Gauge.builder("inventory.leak.entries", snapshots, Map::size)
                .description("Entries in the never-evicted snapshot cache (leak scenario)")
                .register(registry);
        Gauge.builder("inventory.leak.enabled", this.enabled, b -> b.get() ? 1 : 0)
                .description("1 while the leak scenario is active")
                .register(registry);
    }

    /** Called on every /api/inventory request. No-op unless the leak is on. */
    public void remember(Object response) {
        if (!enabled.get()) {
            return;
        }
        long max = maxBytes.get();
        int size = kbPerRequest.get() * 1024;
        if (max > 0 && retainedBytes.get() + size > max) {
            if (capLogged.compareAndSet(false, true)) {
                log.warn("Snapshot cache hit safety cap ({} MB), no longer growing", max / 1024 / 1024);
            }
            return;
        }
        byte[] snapshot = new byte[size];
        // Touch the payload so it is real, resident data, not just a header.
        byte[] head = String.valueOf(response).getBytes();
        System.arraycopy(head, 0, snapshot, 0, Math.min(head.length, size));
        snapshots.put(UUID.randomUUID().toString(), snapshot);
        retainedBytes.addAndGet(size);
    }

    public void start(Integer kb, Long maxMb) {
        if (kb != null && kb > 0) {
            kbPerRequest.set(kb);
        }
        if (maxMb != null && maxMb >= 0) {
            maxBytes.set(maxMb * 1024 * 1024);
        }
        capLogged.set(false);
        enabled.set(true);
        log.warn("Leak scenario STARTED: {} KB retained per /api/inventory request, cap {} MB",
                kbPerRequest.get(), maxBytes.get() / 1024 / 1024);
    }

    /** Stops growing, but keeps what is already retained (heap stays high). */
    public void stop() {
        enabled.set(false);
        log.warn("Leak scenario STOPPED: cache no longer grows, {} MB still retained",
                retainedBytes.get() / 1024 / 1024);
    }

    /** Stops and frees everything; heap drops back after the next GC. */
    public void reset() {
        enabled.set(false);
        snapshots.clear();
        retainedBytes.set(0);
        capLogged.set(false);
        log.warn("Leak scenario RESET: snapshot cache cleared");
    }

    public Map<String, Object> status() {
        return Map.of(
                "enabled", enabled.get(),
                "kbPerRequest", kbPerRequest.get(),
                "maxMb", maxBytes.get() / 1024 / 1024,
                "entries", snapshots.size(),
                "retainedMb", retainedBytes.get() / 1024 / 1024
        );
    }
}
