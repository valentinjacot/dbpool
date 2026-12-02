package com.afi.inventory;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * Demo switch for the memory-leak scenario. Driven by loadtest/memleak.sh
 * and loadtest/memleak.js; independent of the orders pool overload.
 *
 *   POST /api/inventory/admin/leak/start?kbPerRequest=64&maxMb=150
 *   POST /api/inventory/admin/leak/stop    (stop growing, keep memory)
 *   POST /api/inventory/admin/leak/reset   (stop and free memory)
 *   GET  /api/inventory/admin/leak         (status)
 */
@RestController
public class LeakAdminController {

    private final SnapshotCache cache;

    public LeakAdminController(SnapshotCache cache) {
        this.cache = cache;
    }

    @GetMapping("/api/inventory/admin/leak")
    public Map<String, Object> status() {
        return cache.status();
    }

    @PostMapping("/api/inventory/admin/leak/start")
    public Map<String, Object> start(@RequestParam(required = false) Integer kbPerRequest,
                                     @RequestParam(required = false) Long maxMb) {
        cache.start(kbPerRequest, maxMb);
        return cache.status();
    }

    @PostMapping("/api/inventory/admin/leak/stop")
    public Map<String, Object> stop() {
        cache.stop();
        return cache.status();
    }

    @PostMapping("/api/inventory/admin/leak/reset")
    public Map<String, Object> reset() {
        cache.reset();
        return cache.status();
    }
}
