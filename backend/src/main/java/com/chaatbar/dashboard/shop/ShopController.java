package com.chaatbar.dashboard.shop;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/** Public storefront API (no login: customers use it) and the owner's online-sales API. */
@RestController
public class ShopController {
    private final WebOrderService shop;
    private final Map<String, Deque<Long>> recent = new ConcurrentHashMap<>();
    static final int LIMIT = 8; static final long WINDOW_MS = 10 * 60_000L;

    public ShopController(WebOrderService shop) { this.shop = shop; }

    @GetMapping("/api/shop/menu") public ResponseEntity<Map<String, Object>> menu() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Map.of("items", shop.menu(), "taxPercent", WebOrderService.TAX_PERCENT));
    }

    @PostMapping("/api/shop/orders") public ResponseEntity<Map<String, Object>> order(@RequestBody WebOrderService.Request body, HttpServletRequest req) {
        throttle(clientKey(req));
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore()).body(shop.place(body));
    }

    @GetMapping("/api/online-sales") public ResponseEntity<Map<String, Object>> sales(@RequestParam(required = false) String from, @RequestParam(required = false) String to) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(shop.sales(from, to));
    }
    @PostMapping("/api/online-sales/{id}/paid") public Map<String, Object> paid(@PathVariable long id) { shop.settle(id, true); return Map.of("ok", true); }
    @PostMapping("/api/online-sales/{id}/cancel") public Map<String, Object> cancel(@PathVariable long id) { shop.settle(id, false); return Map.of("ok", true); }

    private static String clientKey(HttpServletRequest r) {
        String xff = r.getHeader("X-Forwarded-For");
        return xff != null && !xff.isBlank() ? xff.split(",")[0].trim() : r.getRemoteAddr();
    }
    /** A small per-address limit so the public endpoint cannot be used to flood the database. */
    private void throttle(String key) {
        long now = System.currentTimeMillis();
        Deque<Long> q = recent.computeIfAbsent(key, k -> new ArrayDeque<>());
        synchronized (q) {
            while (!q.isEmpty() && now - q.peekFirst() > WINDOW_MS) q.pollFirst();
            if (q.size() >= LIMIT) throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Too many orders from this connection. Please try again in a few minutes.");
            q.addLast(now);
        }
        if (recent.size() > 5000) recent.entrySet().removeIf(e -> e.getValue().isEmpty() || now - e.getValue().peekLast() > WINDOW_MS);
    }
}
