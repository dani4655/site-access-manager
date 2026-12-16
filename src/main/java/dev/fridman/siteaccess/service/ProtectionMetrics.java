package dev.fridman.siteaccess.service;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

@Component
public class ProtectionMetrics {

    public static final String REPLAYS = "idempotency.replays";
    public static final String LOCKOUTS = "auth.login.lockouts";
    public static final String FALLBACKS = "redis.fallbacks";

    private final MeterRegistry registry;

    public ProtectionMetrics(MeterRegistry registry) {
        this.registry = registry;
    }

    public void replay(String operation) {
        counter(REPLAYS, "Stored gate responses returned for a repeated Idempotency-Key", "operation", operation)
                .increment();
    }

    public void lockout(String scope) {
        counter(LOCKOUTS, "Login attempts rejected because the username or client IP is temporarily locked", "scope", scope)
                .increment();
    }

    public void redisFallback(String operation) {
        counter(FALLBACKS, "Gate or login calls that proceeded because Redis was unavailable", "operation", operation)
                .increment();
    }

    private Counter counter(String name, String description, String tagKey, String tagValue) {
        return Counter.builder(name)
                .description(description)
                .tag(tagKey, tagValue)
                .register(registry);
    }
}
