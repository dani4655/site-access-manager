package dev.fridman.siteaccess.outbox;

import dev.fridman.siteaccess.domain.GateEvent;
import dev.fridman.siteaccess.domain.GateEventType;
import dev.fridman.siteaccess.domain.Permit;
import dev.fridman.siteaccess.domain.PersonType;
import dev.fridman.siteaccess.domain.Zone;
import dev.fridman.siteaccess.domain.ZoneSensitivity;
import java.time.Instant;
import java.util.Comparator;
import java.util.UUID;

/**
 * Schema version 1 of the JSON body published to {@code site.gate-events} and {@code site.permit-events}.
 * Field mapping to the anomaly detector lives in {@code docs/events.md}.
 */
public record SiteEventPayload(
        int schemaVersion,
        UUID eventId,
        String eventType,
        Instant occurredAt,
        String siteZone,
        String readerId,
        String personRef,
        String result,
        String reason,
        String personType,
        String zoneSensitivity) {

    public static final int SCHEMA_VERSION = 1;

    public static final String GATE_ENTRY = "gate.entry";
    public static final String GATE_EXIT = "gate.exit";
    public static final String GATE_DENIED = "gate.denied";
    public static final String PERMIT_REQUESTED = "permit.requested";
    public static final String PERMIT_APPROVED = "permit.approved";
    public static final String PERMIT_REJECTED = "permit.rejected";
    public static final String PERMIT_REVOKED = "permit.revoked";
    public static final String PERMIT_EXPIRED = "permit.expired";

    public static final String RESULT_GRANTED = "granted";
    public static final String RESULT_DENIED = "denied";

    public static SiteEventPayload gate(UUID eventId, GateEvent event) {
        Zone zone = event.getZone();
        String eventType = switch (event.getEventType()) {
            case CHECK_IN -> GATE_ENTRY;
            case CHECK_OUT -> GATE_EXIT;
            case DENIED -> GATE_DENIED;
        };
        String result = event.getEventType() == GateEventType.DENIED ? RESULT_DENIED : RESULT_GRANTED;
        String siteZone = zone == null ? event.getSite().getCode() : zone.getCode();
        String sensitivity = zone == null ? "low" : sensitivity(zone.getSensitivity());
        return new SiteEventPayload(
                SCHEMA_VERSION,
                eventId,
                eventType,
                event.getOccurredAt(),
                siteZone,
                event.getGateName(),
                personRef(event.getPerson().getId()),
                result,
                event.getDenialReason(),
                personType(event.getPerson().getPersonType()),
                sensitivity);
    }

    public static SiteEventPayload permit(UUID eventId, Permit permit, String eventType, String reason, Instant occurredAt) {
        String result = eventType.startsWith("permit.") ? eventType.substring("permit.".length()) : eventType;
        return new SiteEventPayload(
                SCHEMA_VERSION,
                eventId,
                eventType,
                occurredAt,
                permit.getSite().getCode(),
                null,
                personRef(permit.getSubject().getId()),
                result,
                reason,
                personType(permit.getSubject().getPersonType()),
                sensitivity(highest(permit)));
    }

    public static String personRef(long personId) {
        return Long.toString(personId);
    }

    public static String personType(PersonType type) {
        return type.name().toLowerCase(java.util.Locale.ROOT);
    }

    public static String sensitivity(ZoneSensitivity sensitivity) {
        if (sensitivity == null) {
            return "low";
        }
        return switch (sensitivity) {
            case PUBLIC -> "low";
            case CONTROLLED -> "medium";
            case RESTRICTED -> "high";
            case CRITICAL -> "critical";
        };
    }

    private static ZoneSensitivity highest(Permit permit) {
        return permit.getZones().stream()
                .map(Zone::getSensitivity)
                .max(Comparator.comparingInt(ZoneSensitivity::ordinal))
                .orElse(null);
    }
}
