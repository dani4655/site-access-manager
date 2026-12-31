package dev.fridman.siteaccess.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.fridman.siteaccess.domain.Permit;
import dev.fridman.siteaccess.repository.PermitRepository;
import dev.fridman.siteaccess.repository.SafetyTrainingRepository;
import dev.fridman.siteaccess.service.PermitService;
import dev.fridman.siteaccess.support.AbstractIntegrationTest;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class GateOperationsTest extends AbstractIntegrationTest {

    @Autowired
    PermitRepository permits;

    @Autowired
    SafetyTrainingRepository trainings;

    @Autowired
    PermitService permitService;

    @Test
    void checkInRosterAndCheckOutFollowThePermit() throws Exception {
        World world = newWorld();
        long visitorId = visitor(world, "Nora");
        train(world.managerToken, visitorId, "SITE_INDUCTION", LocalDate.now().plusDays(30));
        train(world.managerToken, visitorId, "RESTRICTED_AREA", LocalDate.now().plusDays(30));
        var permit = requestPermit(world.hostToken, world, visitorId, List.of(world.productionId, world.cleanroomId),
                Instant.now().plus(8, ChronoUnit.HOURS));
        postJson(world.managerToken, "/api/v1/permits/" + permit.get("id").asLong() + "/approve",
                Map.of("note", "Ready for the gate"), status().isOk());

        var admitted = postJson(world.guardToken, "/api/v1/gates/check-in", Map.of(
                "permitReference", permit.get("reference").asString(),
                "gateName", "Gate A",
                "zoneId", world.cleanroomId,
                "note", "Escort assigned"), status().isOk());
        assertThat(admitted.get("outcome").asString()).isEqualTo("CHECKED_IN");
        assertThat(admitted.get("warnings").toString()).contains("Escort required");

        var roster = getJson(world.guardToken, "/api/v1/sites/" + world.siteId + "/on-site", status().isOk());
        assertThat(roster).hasSize(1);
        assertThat(roster.get(0).get("permitReference").asString()).isEqualTo(permit.get("reference").asString());
        assertThat(roster.get(0).get("permitStatus").asString()).isEqualTo("APPROVED");
        assertThat(roster.get(0).get("currentZoneCode").asString()).isEqualTo("CLEANROOM");
        assertThat(roster.get(0).get("zoneCodes").toString()).contains("CLEANROOM");

        var duplicate = postJson(world.guardToken, "/api/v1/gates/check-in", Map.of(
                "permitReference", permit.get("reference").asString(),
                "gateName", "Gate A"), status().isOk());
        assertThat(duplicate.get("outcome").asString()).isEqualTo("DENIED");
        assertThat(duplicate.get("reasonCode").asString()).isEqualTo("ALREADY_ON_SITE");

        postJson(world.managerToken, "/api/v1/permits/" + permit.get("id").asLong() + "/revoke",
                Map.of("note", "Work stopped after an alarm"), status().isOk());
        var stillInside = getJson(world.guardToken, "/api/v1/sites/" + world.siteId + "/on-site", status().isOk());
        assertThat(stillInside.get(0).get("permitStatus").asString()).isEqualTo("REVOKED");

        var left = postJson(world.guardToken, "/api/v1/gates/check-out", Map.of(
                "personId", visitorId,
                "siteId", world.siteId,
                "gateName", "Gate A"), status().isOk());
        assertThat(left.get("outcome").asString()).isEqualTo("CHECKED_OUT");
        assertThat(left.get("message").asString()).contains("REVOKED");
        assertThat(getJson(world.guardToken, "/api/v1/sites/" + world.siteId + "/on-site", status().isOk())).isEmpty();

        var refused = postJson(world.guardToken, "/api/v1/gates/check-in", Map.of(
                "permitReference", permit.get("reference").asString(),
                "gateName", "Gate A"), status().isOk());
        assertThat(refused.get("outcome").asString()).isEqualTo("DENIED");
        assertThat(refused.get("reasonCode").asString()).isEqualTo("PERMIT_NOT_ACTIVE");

        postJson(world.guardToken, "/api/v1/gates/check-out", Map.of(
                "personId", visitorId,
                "siteId", world.siteId,
                "gateName", "Gate A"), status().isConflict());

        var report = getJson(world.managerToken, "/api/v1/sites/" + world.siteId + "/gate-activity", status().isOk());
        assertThat(report.get("checkIns").asInt()).isEqualTo(1);
        assertThat(report.get("checkOuts").asInt()).isEqualTo(1);
        assertThat(report.get("denials").asInt()).isEqualTo(2);
        assertThat(report.get("byGate").toString()).contains("Gate A");
    }

    @Test
    void lapsedTrainingIsCaughtAgainAtTheGate() throws Exception {
        World world = newWorld();
        long visitorId = visitor(world, "Ido");
        train(world.managerToken, visitorId, "SITE_INDUCTION", LocalDate.now().plusDays(10));
        var permit = requestPermit(world.hostToken, world, visitorId, List.of(world.productionId),
                Instant.now().plus(4, ChronoUnit.HOURS));
        postJson(world.managerToken, "/api/v1/permits/" + permit.get("id").asLong() + "/approve",
                Map.of("note", "Valid this morning"), status().isOk());

        var certificates = trainings.findByPerson_IdOrderByValidUntilDesc(visitorId);
        certificates.forEach(training -> training.setValidUntil(LocalDate.now().minusDays(1)));
        trainings.saveAll(certificates);

        var denied = postJson(world.guardToken, "/api/v1/gates/check-in", Map.of(
                "permitReference", permit.get("reference").asString(),
                "gateName", "Gate B"), status().isOk());
        assertThat(denied.get("outcome").asString()).isEqualTo("DENIED");
        assertThat(denied.get("reasonCode").asString()).isEqualTo("TRAINING_INVALID");
    }

    @Test
    void expiringQueueAndExpiryJob() throws Exception {
        World world = newWorld();
        long soonId = visitor(world, "Soon");
        long laterId = visitor(world, "Later");
        train(world.managerToken, soonId, "SITE_INDUCTION", LocalDate.now().plusDays(30));
        train(world.managerToken, laterId, "SITE_INDUCTION", LocalDate.now().plusDays(30));
        var soon = requestPermit(world.hostToken, world, soonId, List.of(world.lobbyId), Instant.now().plus(2, ChronoUnit.HOURS));
        var later = requestPermit(world.hostToken, world, laterId, List.of(world.lobbyId), Instant.now().plus(10, ChronoUnit.DAYS));
        postJson(world.managerToken, "/api/v1/permits/" + soon.get("id").asLong() + "/approve", Map.of("note", "short visit"), status().isOk());
        postJson(world.managerToken, "/api/v1/permits/" + later.get("id").asLong() + "/approve", Map.of("note", "long visit"), status().isOk());

        var expiring = getJson(world.guardToken, "/api/v1/permits/expiring?siteId=" + world.siteId + "&withinHours=48", status().isOk());
        assertThat(expiring.toString()).contains(soon.get("reference").asString());
        assertThat(expiring.toString()).doesNotContain(later.get("reference").asString());

        Permit permit = permits.findById(soon.get("id").asLong()).orElseThrow();
        permit.setValidFrom(Instant.now().minus(3, ChronoUnit.HOURS));
        permit.setValidUntil(Instant.now().minus(1, ChronoUnit.MINUTES));
        permits.saveAndFlush(permit);

        assertThat(permitService.expireDue()).isGreaterThanOrEqualTo(1);
        var expired = getJson(world.managerToken, "/api/v1/permits/" + permit.getId(), status().isOk());
        assertThat(expired.get("status").asString()).isEqualTo("EXPIRED");

        var audit = getJson(world.managerToken, "/api/v1/audit?action=PERMIT_EXPIRED&entityId=" + permit.getId(), status().isOk());
        assertThat(audit.get("totalElements").asInt()).isGreaterThanOrEqualTo(1);
    }
}
