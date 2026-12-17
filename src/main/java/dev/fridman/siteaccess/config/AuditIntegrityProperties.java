package dev.fridman.siteaccess.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app.audit")
public record AuditIntegrityProperties(
        String hmacKey,
        int checkpointEveryEntries,
        Duration checkpointEvery) {

    public static final String DEMO_HMAC_KEY = "demo-only-audit-hmac-key-not-a-secret";
}
