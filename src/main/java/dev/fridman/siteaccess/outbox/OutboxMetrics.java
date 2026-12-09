package dev.fridman.siteaccess.outbox;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.MeterBinder;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import org.springframework.stereotype.Component;

@Component
public class OutboxMetrics implements MeterBinder {

    private final OutboxEventRepository events;
    private final Clock clock;

    public OutboxMetrics(OutboxEventRepository events, Clock clock) {
        this.events = events;
        this.clock = clock;
    }

    @Override
    public void bindTo(MeterRegistry registry) {
        Gauge.builder("outbox.pending", events, repository -> (double) repository.countByStatus(OutboxStatus.PENDING))
                .description("Outbox rows not yet published")
                .register(registry);
        Gauge.builder("outbox.lag", this, metrics -> metrics.lagSeconds())
                .description("Age in seconds of the oldest pending outbox row. Zero when the outbox is empty")
                .baseUnit("seconds")
                .register(registry);
    }

    private double lagSeconds() {
        Instant oldest = events.oldestCreatedAt(OutboxStatus.PENDING);
        if (oldest == null) {
            return 0d;
        }
        long millis = Duration.between(oldest, clock.instant()).toMillis();
        return Math.max(millis, 0L) / 1000d;
    }
}
