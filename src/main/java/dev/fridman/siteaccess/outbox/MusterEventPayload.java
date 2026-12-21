package dev.fridman.siteaccess.outbox;

import java.time.Instant;
import java.util.UUID;

/**
 * JSON body published to {@code site.muster-events}. Field mapping is documented in {@code docs/events.md}.
 */
public record MusterEventPayload(
        int schemaVersion,
        UUID eventId,
        String eventType,
        Instant occurredAt,
        long siteId,
        String siteCode,
        long musterId,
        String personRef,
        String result,
        String reason,
        String musterPoint,
        Integer headcount) {

    public static final int SCHEMA_VERSION = 1;

    public static final String TRIGGERED = "muster.triggered";
    public static final String CHECK_OFF = "muster.check-off";
    public static final String CLOSED = "muster.closed";

    public String messageKey() {
        return Long.toString(musterId);
    }
}
