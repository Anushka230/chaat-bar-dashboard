package com.chaatbar.dashboard.tips;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/** Tip report for the owner's dashboard (behind the owner login like every /api route). */
@RestController
@RequestMapping("/api/tips")
public class TipController {
    private final TipService tips;
    public TipController(TipService tips) { this.tips = tips; }
    @GetMapping public ResponseEntity<Map<String, Object>> report(@RequestParam(required = false) String from, @RequestParam(required = false) String to) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(tips.report(from, to));
    }
}
