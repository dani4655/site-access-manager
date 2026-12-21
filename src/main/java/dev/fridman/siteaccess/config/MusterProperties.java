package dev.fridman.siteaccess.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app.muster")
public record MusterProperties(Duration sseTimeout, Duration heartbeat) {

    public MusterProperties {
        if (sseTimeout == null) {
            sseTimeout = Duration.ofMinutes(30);
        }
        if (heartbeat == null) {
            heartbeat = Duration.ofSeconds(15);
        }
    }
}
