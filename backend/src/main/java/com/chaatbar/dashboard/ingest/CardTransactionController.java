package com.chaatbar.dashboard.ingest;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/** Read-only view of the imported card transactions (behind the owner login like every /api route). */
@RestController
@RequestMapping("/api/card-transactions")
public class CardTransactionController {
    private final CardTransactionService cards;
    public CardTransactionController(CardTransactionService cards) { this.cards = cards; }

    @GetMapping public ResponseEntity<Map<String, Object>> list(@RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "50") int size, @RequestParam(required = false) String q,
                                                              @RequestParam(required = false) String from, @RequestParam(required = false) String to, @RequestParam(required = false) String loyalty, @RequestParam(required = false) String match) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(cards.list(page, size, q, from, to, loyalty, match));
    }
    @GetMapping("/{id}") public ResponseEntity<Map<String, Object>> one(@PathVariable long id) { return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(cards.get(id)); }
}
