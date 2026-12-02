package com.chaatbar.dashboard.pos;

import com.chaatbar.dashboard.AppProps;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/pos")
public class PosController {
    private static final int MAX_PER_MINUTE = 300;
    private final PosService pos; private final String secret; private final List<PosConnector> connectors;
    private final Deque<Long> hits = new ArrayDeque<>();

    public PosController(PosService pos, AppProps props, List<PosConnector> connectors) { this.pos = pos; this.secret = props.posWebhookSecret(); this.connectors = connectors; }

    /**
     * Live order delivery. Authenticated by either
     *   X-Pos-Signature: sha256=HEX(HMAC_SHA256(POS_WEBHOOK_SECRET, raw request body))   (preferred), or
     *   X-Api-Key: POS_WEBHOOK_SECRET                                                    (for POS software that cannot sign).
     * Body: one order object or an array (max 1000). Idempotent on externalId.
     */
    @PostMapping(value = "/orders", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Map<String, Object>> orders(@RequestHeader(value = "X-Pos-Signature", required = false) String signature,
                                                      @RequestHeader(value = "X-Api-Key", required = false) String apiKey, @RequestBody String body) {
        if (secret.isBlank()) throw new ResponseStatusException(HttpStatus.FORBIDDEN, "POS webhook is not configured (POS_WEBHOOK_SECRET is not set)");
        if (!rateOk()) throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Too many requests");
        if (!authentic(signature, apiKey, body)) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid signature");
        PosService.Outcome o = pos.receive(body, PosService.Kind.WEBHOOK);
        HttpStatus st = o.status().equals("FAILED") ? (o.accepted() == 0 && o.failed() > 0 && o.errors().isEmpty() ? HttpStatus.BAD_REQUEST : HttpStatus.UNPROCESSABLE_ENTITY) : HttpStatus.OK;
        return ResponseEntity.status(st).body(Map.of("logId", o.logId(), "status", o.status(), "received", o.received(), "accepted", o.accepted(), "duplicates", o.duplicates(), "failed", o.failed(), "errors", o.errors()));
    }

    @GetMapping("/status")
    public Map<String, Object> status() { return pos.status(!secret.isBlank()); }

    @GetMapping("/logs")
    public List<Map<String, Object>> logs(@RequestParam(defaultValue = "50") int limit) { return pos.logs(limit); }

    @PostMapping("/logs/{id}/retry")
    public Map<String, Object> retry(@PathVariable long id) {
        PosService.Outcome o = pos.retry(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "That event has no stored payload to retry"));
        return Map.of("status", o.status(), "accepted", o.accepted(), "duplicates", o.duplicates(), "failed", o.failed());
    }

    /** Pull from every configured connector now. In pure webhook mode there is nothing to pull. */
    @PostMapping("/sync")
    public Map<String, Object> sync() {
        List<PosConnector> active = connectors.stream().filter(PosConnector::configured).toList();
        if (active.isEmpty()) throw new ResponseStatusException(HttpStatus.CONFLICT, "No pull connector is configured. In webhook mode the POS pushes orders to /api/pos/orders; for file drops set POS_IMPORT_DIR.");
        int pulled = 0;
        for (PosConnector c : active) pulled += c.pull();
        return Map.of("connectors", active.stream().map(PosConnector::id).toList(), "processed", pulled);
    }

    private boolean authentic(String signature, String apiKey, String body) {
        byte[] key = secret.getBytes(StandardCharsets.UTF_8);
        if (signature != null && !signature.isBlank()) {
            String got = signature.trim().toLowerCase().replaceFirst("^sha256=", "");
            try {
                Mac mac = Mac.getInstance("HmacSHA256"); mac.init(new SecretKeySpec(key, "HmacSHA256"));
                String want = HexFormat.of().formatHex(mac.doFinal(body.getBytes(StandardCharsets.UTF_8)));
                return MessageDigest.isEqual(want.getBytes(StandardCharsets.UTF_8), got.getBytes(StandardCharsets.UTF_8));
            } catch (Exception e) { return false; }
        }
        return apiKey != null && MessageDigest.isEqual(apiKey.getBytes(StandardCharsets.UTF_8), key);
    }

    private synchronized boolean rateOk() {
        long now = System.currentTimeMillis();
        while (!hits.isEmpty() && hits.peekFirst() < now - 60_000) hits.pollFirst();
        if (hits.size() >= MAX_PER_MINUTE) return false;
        hits.addLast(now); return true;
    }
}
