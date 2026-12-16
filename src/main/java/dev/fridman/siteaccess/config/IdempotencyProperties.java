package dev.fridman.siteaccess.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app.idempotency")
public class IdempotencyProperties {

    private Duration ttl = Duration.ofHours(24);

    /**
     * How long a duplicate request waits for the first request to store its response.
     * The name is not a record component: {@code wait} clashes with {@link Object#wait()}.
     */
    private Duration wait = Duration.ofSeconds(10);

    public Duration getTtl() {
        if (ttl == null || ttl.isZero() || ttl.isNegative()) {
            return Duration.ofHours(24);
        }
        return ttl;
    }

    public void setTtl(Duration ttl) {
        this.ttl = ttl;
    }

    public Duration getWait() {
        if (wait == null || wait.isZero() || wait.isNegative()) {
            return Duration.ofSeconds(10);
        }
        return wait;
    }

    public void setWait(Duration wait) {
        this.wait = wait;
    }
}
