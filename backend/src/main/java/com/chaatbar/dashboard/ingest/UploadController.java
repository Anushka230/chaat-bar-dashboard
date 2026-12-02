package com.chaatbar.dashboard.ingest;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.List;
import java.util.Map;

/** Owner-only. The browser sends one request per file (so each has its own progress bar); processing happens in the background. */
@RestController
@RequestMapping("/api/uploads")
public class UploadController {
    private final UploadService uploads;
    public UploadController(UploadService uploads) { this.uploads = uploads; }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<Map<String, Object>> upload(@RequestParam("file") MultipartFile file, Authentication auth) throws IOException {
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(uploads.submit(file.getOriginalFilename(), file.getBytes(), auth.getName()));
    }

    @GetMapping public List<Map<String, Object>> list() { return uploads.list(); }
    @GetMapping("/{id}") public Map<String, Object> one(@PathVariable long id) { return uploads.get(id); }
    @PostMapping("/{id}/retry") public Map<String, Object> retry(@PathVariable long id) { return uploads.retry(id); }
}
