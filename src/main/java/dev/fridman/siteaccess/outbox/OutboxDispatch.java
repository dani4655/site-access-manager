package dev.fridman.siteaccess.outbox;

import dev.fridman.siteaccess.config.OutboxProperties;
import dev.fridman.siteaccess.tracing.TraceContext;
import java.time.Clock;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@ConditionalOnProperty(prefix = "app.kafka", name = "enabled", havingValue = "true")
public class OutboxDispatch {

    private static final Logger log = LoggerFactory.getLogger(OutboxDispatch.class);
    private static final int ERROR_LIMIT = 1000;

    private final OutboxEventRepository events;
    private final OutboxMessagePublisher publisher;
    private final OutboxProperties properties;
    private final Clock clock;
    private final TraceContext traces;

    public OutboxDispatch(
            OutboxEventRepository events,
            OutboxMessagePublisher publisher,
            OutboxProperties properties,
            Clock clock,
            TraceContext traces) {
        this.events = events;
        this.publisher = publisher;
        this.properties = properties;
        this.clock = clock;
        this.traces = traces;
    }

    @Transactional
    public boolean publishOne(Long id) {
        OutboxEvent event = events.lockById(id).orElse(null);
        Instant now = clock.instant();
        if (event == null || event.getStatus() != OutboxStatus.PENDING || event.getNextAttemptAt().isAfter(now)) {
            return false;
        }
        if (events.existsByStatusAndMessageKeyAndIdLessThan(OutboxStatus.PENDING, event.getMessageKey(), event.getId())) {
            return false;
        }
        try (TraceContext.Scope ignored = traces.restore(event.getTraceparent(), event.getTracestate())) {
            publisher.publish(event);
            event.setStatus(OutboxStatus.SENT);
            event.setSentAt(now);
            event.setLastError(null);
            return true;
        } catch (RuntimeException exception) {
            int attempts = event.getAttempts() + 1;
            long delay = backoffMillis(attempts, properties.retryMinMs(), properties.retryMaxMs());
            event.setAttempts(attempts);
            event.setNextAttemptAt(now.plusMillis(delay));
            event.setLastError(rootMessage(exception));
            log.warn(
                    "Outbox publish failed for event {} (attempt {}), retrying in {} ms: {}",
                    event.getEventId(),
                    attempts,
                    delay,
                    exception.toString());
            return false;
        }
    }

    static long backoffMillis(int attempts, long minMs, long maxMs) {
        if (minMs <= 0 || maxMs <= 0) {
            return 0L;
        }
        int shift = Math.min(Math.max(attempts - 1, 0), 20);
        long factor = 1L << shift;
        if (minMs > Long.MAX_VALUE / factor) {
            return maxMs;
        }
        return Math.min(minMs * factor, maxMs);
    }

    private static String rootMessage(Throwable exception) {
        Throwable cursor = exception;
        while (cursor.getCause() != null && cursor.getCause() != cursor) {
            cursor = cursor.getCause();
        }
        String message = cursor.getMessage();
        if (message == null || message.isBlank()) {
            message = cursor.getClass().getSimpleName();
        }
        return message.length() <= ERROR_LIMIT ? message : message.substring(0, ERROR_LIMIT);
    }
}
