package dev.fridman.siteaccess.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app.outbox")
public record OutboxProperties(
        int batchSize,
        long pollMs,
        long publishTimeoutMs,
        long retryMinMs,
        long retryMaxMs) {
}
