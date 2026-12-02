package com.afi.inventory;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

@RestController
public class InventoryController {

    private final JdbcTemplate jdbcTemplate;
    private final SnapshotCache snapshotCache;

    public InventoryController(JdbcTemplate jdbcTemplate, SnapshotCache snapshotCache) {
        this.jdbcTemplate = jdbcTemplate;
        this.snapshotCache = snapshotCache;
    }

    @GetMapping("/api/inventory")
    public List<Map<String, Object>> list() {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT p.sku, p.name, i.quantity " +
                        "FROM appdb.inventory i JOIN appdb.products p ON p.id = i.product_id " +
                        "ORDER BY p.id");
        // No-op unless the memory-leak scenario is switched on (SnapshotCache).
        snapshotCache.remember(rows);
        return rows;
    }

    @GetMapping("/api/inventory/health")
    public Map<String, Object> health() {
        Integer result = jdbcTemplate.queryForObject("SELECT 1", Integer.class);
        return Map.of("status", "ok", "check", result);
    }
}
