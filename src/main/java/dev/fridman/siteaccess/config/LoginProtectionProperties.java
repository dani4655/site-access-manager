package dev.fridman.siteaccess.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app.login-protection")
public record LoginProtectionProperties(int maxFailures, Duration window) {

    public LoginProtectionProperties {
        if (maxFailures <= 0) {
            maxFailures = 5;
        }
        if (window == null || window.isZero() || window.isNegative()) {
            window = Duration.ofMinutes(15);
        }
    }
}
