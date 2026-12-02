package com.chaatbar.dashboard;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.util.List;

/** All application settings. Secrets are read from the environment only and are never logged. */
@ConfigurationProperties(prefix = "app")
public record AppProps(
        @DefaultValue("America/Chicago") String timezone,
        @DefaultValue("http://localhost:4200") List<String> corsOrigins,
        @DefaultValue("") String jwtSecret,
        @DefaultValue("12") int jwtTtlHours,
        @DefaultValue("") String ownerEmail,
        @DefaultValue("") String ownerPassword,
        @DefaultValue("false") boolean ownerReset,
        @DefaultValue("") String posWebhookSecret,
        @DefaultValue("") String importDir,
        @DefaultValue("60000") long syncIntervalMs,
        @DefaultValue("40") int uploadMaxMb,
        @DefaultValue("true") boolean ocrEnabled,
        @DefaultValue("tesseract") String ocrCommand) {
}
