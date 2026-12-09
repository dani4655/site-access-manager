package dev.fridman.siteaccess.outbox;

import static org.assertj.core.api.Assertions.assertThat;

import dev.fridman.siteaccess.domain.GateEvent;
import dev.fridman.siteaccess.domain.GateEventType;
import dev.fridman.siteaccess.domain.Permit;
import dev.fridman.siteaccess.domain.Person;
import dev.fridman.siteaccess.domain.PersonType;
import dev.fridman.siteaccess.domain.Site;
import dev.fridman.siteaccess.domain.Zone;
import dev.fridman.siteaccess.domain.ZoneSensitivity;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class SiteEventPayloadTest {

    @Test
    void gateReadWithoutAZoneUsesTheSiteCodeAndLowSensitivity() {
        SiteEventPayload payload = SiteEventPayload.gate(UUID.randomUUID(), gate(null, GateEventType.CHECK_IN, null));

        assertThat(payload.schemaVersion()).isEqualTo(1);
        assertThat(payload.eventType()).isEqualTo(SiteEventPayload.GATE_ENTRY);
        assertThat(payload.siteZone()).isEqualTo("NORTH");
        assertThat(payload.readerId()).isEqualTo("Gate A");
        assertThat(payload.personRef()).isEqualTo("15");
        assertThat(payload.result()).isEqualTo("granted");
        assertThat(payload.reason()).isNull();
        assertThat(payload.personType()).isEqualTo("visitor");
        assertThat(payload.zoneSensitivity()).isEqualTo("low");
    }

    @Test
    void deniedReadKeepsTheReasonAndMapsSensitivity() {
        Zone zone = zone("CLEAN", ZoneSensitivity.CRITICAL);
        SiteEventPayload payload = SiteEventPayload.gate(
                UUID.randomUUID(), gate(zone, GateEventType.DENIED, "WATCHLIST_DENY"));

        assertThat(payload.eventType()).isEqualTo(SiteEventPayload.GATE_DENIED);
        assertThat(payload.siteZone()).isEqualTo("CLEAN");
        assertThat(payload.result()).isEqualTo("denied");
        assertThat(payload.reason()).isEqualTo("WATCHLIST_DENY");
        assertThat(payload.zoneSensitivity()).isEqualTo("critical");
    }

    @Test
    void permitUsesTheSiteAndTheHighestZoneSensitivity() {
        Permit permit = new Permit();
        permit.setSite(site());
        permit.setSubject(person());
        permit.setZones(new LinkedHashSet<>(Set.of(
                zone("LOBBY", ZoneSensitivity.PUBLIC),
                zone("CLEAN", ZoneSensitivity.RESTRICTED))));
        Instant when = Instant.parse("2026-12-09T08:00:00Z");

        SiteEventPayload payload = SiteEventPayload.permit(
                UUID.randomUUID(), permit, SiteEventPayload.PERMIT_APPROVED, "Induction is on file", when);

        assertThat(payload.eventType()).isEqualTo("permit.approved");
        assertThat(payload.result()).isEqualTo("approved");
        assertThat(payload.siteZone()).isEqualTo("NORTH");
        assertThat(payload.readerId()).isNull();
        assertThat(payload.reason()).isEqualTo("Induction is on file");
        assertThat(payload.zoneSensitivity()).isEqualTo("high");
        assertThat(payload.occurredAt()).isEqualTo(when);
    }

    @Test
    void backoffDoublesUntilTheCap() {
        assertThat(OutboxDispatch.backoffMillis(1, 1000, 300_000)).isEqualTo(1000);
        assertThat(OutboxDispatch.backoffMillis(2, 1000, 300_000)).isEqualTo(2000);
        assertThat(OutboxDispatch.backoffMillis(3, 1000, 300_000)).isEqualTo(4000);
        assertThat(OutboxDispatch.backoffMillis(20, 1000, 300_000)).isEqualTo(300_000);
        assertThat(OutboxDispatch.backoffMillis(1, 0, 0)).isZero();
    }

    private static GateEvent gate(Zone zone, GateEventType type, String reason) {
        GateEvent event = new GateEvent();
        event.setSite(site());
        event.setPerson(person());
        event.setZone(zone);
        event.setEventType(type);
        event.setGateName("Gate A");
        event.setOccurredAt(Instant.parse("2026-12-09T08:15:00Z"));
        event.setDenialReason(reason);
        return event;
    }

    private static Site site() {
        Site site = new Site();
        site.setCode("NORTH");
        return site;
    }

    private static Person person() {
        Person person = new Person();
        person.setId(15L);
        person.setPersonType(PersonType.VISITOR);
        return person;
    }

    private static Zone zone(String code, ZoneSensitivity sensitivity) {
        Zone zone = new Zone();
        zone.setCode(code);
        zone.setSensitivity(sensitivity);
        return zone;
    }
}
