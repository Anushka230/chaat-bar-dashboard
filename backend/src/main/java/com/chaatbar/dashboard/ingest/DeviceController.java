package com.chaatbar.dashboard.ingest;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/** Read-only view of the merchant system's devices (behind the owner login like every /api route). */
@RestController
@RequestMapping("/api/devices")
public class DeviceController {
    private final DeviceInventoryService devices;
    public DeviceController(DeviceInventoryService devices) { this.devices = devices; }
    @GetMapping public ResponseEntity<Map<String, Object>> list() { return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(devices.list()); }
}
