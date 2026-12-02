package com.chaatbar.dashboard.ingest;

/** Result of processing one uploaded file; mapped onto upload_history by {@link UploadService}. */
public record Outcome(String status, int imported, int skipped, int failed, String message) {
    public static Outcome failed(String message) { return new Outcome("FAILED", 0, 0, 1, message); }
}
