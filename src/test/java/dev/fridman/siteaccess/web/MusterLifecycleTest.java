package dev.fridman.siteaccess.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import tools.jackson.databind.JsonNode;
import dev.fridman.siteaccess.audit.AuditVerification;
import dev.fridman.siteaccess.outbox.EventTopics;
import dev.fridman.siteaccess.outbox.MusterEventPayload;
import dev.fridman.siteaccess.outbox.OutboxEvent;
import dev.fridman.siteaccess.outbox.OutboxEventRepository;
import dev.fridman.siteaccess.support.AbstractIntegrationTest;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;

class MusterLifecycleTest extends AbstractIntegrationTest {

    @Autowired
    private OutboxEventRepository outbox;

    @Autowired
    private JdbcTemplate jdbc;

    @Test
    void snapshotIncludesOnlyPeopleWhoseLatestMovementIsACheckIn() throws Exception {
        World world = newWorld();
        Admitted stays = admit(world, "Stay", world.productionId);
        Admitted leaves = admit(world, "Leave", world.cleanroomId);
        long deniedId = visitor(world, "Denied");
        train(world.managerToken, deniedId, "SITE_INDUCTION", LocalDate.now().plusDays(20));
        var deniedPermit = requestPermit(world.hostToken, world, deniedId, List.of(world.productionId),
                Instant.now().plus(6, ChronoUnit.HOURS));
        var refused = postJson(world.guardToken, "/api/v1/gates/check-in", Map.of(
                "permitReference", deniedPermit.get("reference").asString(),
                "gateName", "Gate A",
                "zoneId", world.productionId), status().isOk());
        assertThat(refused.get("outcome").asString()).isEqualTo("DENIED");

        postJson(world.guardToken, "/api/v1/gates/check-out", Map.of(
                "personId", leaves.personId,
                "siteId", world.siteId,
                "gateName", "Gate A"), status().isOk());

        JsonNode muster = postJson(world.managerToken, "/api/v1/sites/" + world.siteId + "/musters",
                Map.of("reason", "Fire alarm in the production hall"), status().isCreated());
        assertThat(muster.get("status").asString()).isEqualTo("ACTIVE");
        assertThat(muster.get("totalHeadcount").asInt()).isEqualTo(1);
        assertThat(muster.get("summary").get("missing").asLong()).isEqualTo(1);
        assertThat(muster.get("entries")).hasSize(1);
        assertThat(muster.get("entries").get(0).get("personId").asLong()).isEqualTo(stays.personId);
        assertThat(muster.get("entries").get(0).get("status").asString()).isEqualTo("MISSING");
        assertThat(muster.get("entries").get(0).get("zoneCode").asString()).isEqualTo("PRODUCTION");

        JsonNode missing = getJson(world.guardToken,
                "/api/v1/sites/" + world.siteId + "/musters/" + muster.get("id").asLong() + "?status=MISSING&zone=PRODUCTION",
                status().isOk());
        assertThat(missing.get("entries")).hasSize(1);

        JsonNode conflict = postJson(world.managerToken, "/api/v1/sites/" + world.siteId + "/musters",
                Map.of("reason", "Second alarm"), status().isConflict());
        assertThat(conflict.get("detail").asString()).contains("active muster");
    }

    @Test
    void checkOffIsIdempotentAllowsAssistanceThenAccountedAndAcceptsLateDiscovery() throws Exception {
        World world = newWorld();
        Admitted person = admit(world, "Neri", world.productionId);
        JsonNode muster = postJson(world.managerToken, "/api/v1/sites/" + world.siteId + "/musters",
                Map.of("reason", "Gas leak"), status().isCreated());
        long musterId = muster.get("id").asLong();
        String checkOff = "/api/v1/sites/" + world.siteId + "/musters/" + musterId + "/check-off";

        JsonNode first = postJson(world.guardToken, checkOff, Map.of(
                "personId", person.personId,
                "status", "ASSISTANCE_NEEDED",
                "musterPoint", "Assembly North",
                "notes", "Needs escort"), status().isOk());
        assertThat(first.get("replayed").asBoolean()).isFalse();
        assertThat(first.get("entry").get("status").asString()).isEqualTo("ASSISTANCE_NEEDED");

        JsonNode replay = postJson(world.guardToken, checkOff, Map.of(
                "personId", person.personId,
                "status", "ASSISTANCE_NEEDED",
                "musterPoint", "Assembly North",
                "notes", "Needs escort"), status().isOk());
        assertThat(replay.get("replayed").asBoolean()).isTrue();
        assertThat(replay.get("summary").get("assistanceNeeded").asLong()).isEqualTo(1);

        JsonNode upgraded = postJson(world.guardToken, checkOff, Map.of(
                "personId", person.personId,
                "status", "ACCOUNTED_FOR",
                "musterPoint", "Assembly North",
                "notes", "Escort arrived"), status().isOk());
        assertThat(upgraded.get("entry").get("status").asString()).isEqualTo("ACCOUNTED_FOR");
        assertThat(upgraded.get("summary").get("accounted").asLong()).isEqualTo(1);
        assertThat(upgraded.get("summary").get("assistanceNeeded").asLong()).isZero();

        long lateId = visitor(world, "Late");
        JsonNode late = postJson(world.guardToken, checkOff, Map.of(
                "personId", lateId,
                "status", "ACCOUNTED_FOR",
                "musterPoint", "Assembly North"), status().isOk());
        assertThat(late.get("entry").get("lateDiscovered").asBoolean()).isTrue();
        assertThat(late.get("summary").get("total").asLong()).isEqualTo(2);

        JsonNode closed = postJson(world.managerToken,
                "/api/v1/sites/" + world.siteId + "/musters/" + musterId + "/close",
                Map.of(), status().isOk());
        assertThat(closed.get("status").asString()).isEqualTo("CLOSED");
        assertThat(closed.get("accountedCount").asLong()).isEqualTo(2);
        assertThat(closed.get("unaccountedCount").asLong()).isZero();
        assertThat(closed.get("assistanceEvents").asLong()).isEqualTo(1);
        assertThat(closed.get("durationSeconds").asLong()).isGreaterThanOrEqualTo(0);

        mockMvc.perform(post(checkOff)
                        .header("Authorization", "Bearer " + world.guardToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "personId", person.personId,
                                "status", "ACCOUNTED_FOR",
                                "musterPoint", "Assembly North"))))
                .andExpect(status().isConflict());

        JsonNode verified = getJson(world.adminToken, "/api/v1/audit/verify", status().isOk());
        assertThat(verified.get("status").asString()).isEqualTo(AuditVerification.OK);

        List<OutboxEvent> musterRows = outbox.findAll().stream()
                .filter(row -> EventTopics.MUSTER_EVENTS.equals(row.getTopic()))
                .filter(row -> Long.toString(musterId).equals(row.getMessageKey()))
                .toList();
        assertThat(musterRows).extracting(OutboxEvent::getEventType)
                .contains(MusterEventPayload.TRIGGERED, MusterEventPayload.CHECK_OFF, MusterEventPayload.CLOSED);
        assertThat(jdbc.queryForObject(
                "select count(*) from audit_log where action in ('MUSTER_TRIGGERED','MUSTER_CHECK_OFF','MUSTER_CLOSED') and entity_id = ?",
                Long.class,
                Long.toString(musterId))).isGreaterThanOrEqualTo(4);
    }

    @Test
    void hostCannotTriggerViewCheckOffOrClose() throws Exception {
        World world = newWorld();
        mockMvc.perform(post("/api/v1/sites/" + world.siteId + "/musters")
                        .header("Authorization", "Bearer " + world.hostToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"Host alarm\"}"))
                .andExpect(status().isForbidden());

        JsonNode muster = postJson(world.managerToken, "/api/v1/sites/" + world.siteId + "/musters",
                Map.of("reason", "Host cannot run this"), status().isCreated());
        long musterId = muster.get("id").asLong();

        mockMvc.perform(get("/api/v1/sites/" + world.siteId + "/musters/" + musterId)
                        .header("Authorization", "Bearer " + world.hostToken))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/v1/sites/" + world.siteId + "/musters/" + musterId + "/check-off")
                        .header("Authorization", "Bearer " + world.hostToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"personId\":1,\"status\":\"ACCOUNTED_FOR\",\"musterPoint\":\"A\"}"))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/v1/sites/" + world.siteId + "/musters/" + musterId + "/close")
                        .header("Authorization", "Bearer " + world.hostToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/sites/" + world.siteId + "/musters/" + musterId + "/stream")
                        .header("Authorization", "Bearer " + world.hostToken)
                        .accept(MediaType.TEXT_EVENT_STREAM))
                .andExpect(status().isForbidden());
    }

    @Test
    void guardCanViewAndCheckOffButCannotTriggerOrClose() throws Exception {
        World world = newWorld();
        Admitted person = admit(world, "GuardView", world.lobbyId);
        mockMvc.perform(post("/api/v1/sites/" + world.siteId + "/musters")
                        .header("Authorization", "Bearer " + world.guardToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"Guard alarm\"}"))
                .andExpect(status().isForbidden());

        JsonNode muster = postJson(world.adminToken, "/api/v1/sites/" + world.siteId + "/musters",
                Map.of("reason", "Admin trigger"), status().isCreated());
        long musterId = muster.get("id").asLong();
        JsonNode viewed = getJson(world.guardToken, "/api/v1/sites/" + world.siteId + "/musters/" + musterId, status().isOk());
        assertThat(viewed.get("entries").get(0).get("personId").asLong()).isEqualTo(person.personId);

        postJson(world.guardToken, "/api/v1/sites/" + world.siteId + "/musters/" + musterId + "/check-off", Map.of(
                "personId", person.personId,
                "status", "ACCOUNTED_FOR",
                "musterPoint", "Lobby point"), status().isOk());

        mockMvc.perform(post("/api/v1/sites/" + world.siteId + "/musters/" + musterId + "/close")
                        .header("Authorization", "Bearer " + world.guardToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isForbidden());
    }

    private Admitted admit(World world, String name, long zoneId) throws Exception {
        long visitorId = visitor(world, name);
        train(world.managerToken, visitorId, "SITE_INDUCTION", LocalDate.now().plusDays(20));
        if (zoneId == world.cleanroomId) {
            train(world.managerToken, visitorId, "RESTRICTED_AREA", LocalDate.now().plusDays(20));
        }
        var permit = requestPermit(world.hostToken, world, visitorId, List.of(zoneId), Instant.now().plus(6, ChronoUnit.HOURS));
        postJson(world.managerToken, "/api/v1/permits/" + permit.get("id").asLong() + "/approve",
                Map.of("note", "Ready"), status().isOk());
        var admitted = postJson(world.guardToken, "/api/v1/gates/check-in", Map.of(
                "permitReference", permit.get("reference").asString(),
                "gateName", "Gate A",
                "zoneId", zoneId), status().isOk());
        assertThat(admitted.get("outcome").asString()).isEqualTo("CHECKED_IN");
        return new Admitted(visitorId);
    }

    private record Admitted(long personId) {
    }
}
