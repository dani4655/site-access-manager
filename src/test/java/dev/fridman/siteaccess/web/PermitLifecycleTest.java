package dev.fridman.siteaccess.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.fridman.siteaccess.support.AbstractIntegrationTest;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;

class PermitLifecycleTest extends AbstractIntegrationTest {

    @Test
    void approvalWaitsForTrainingThenRecordsTheDecision() throws Exception {
        World world = newWorld();
        long visitorId = visitor(world, "Omar");
        var requested = requestPermit(
                world.hostToken,
                world,
                visitorId,
                List.of(world.cleanroomId),
                Instant.now().plus(6, ChronoUnit.HOURS));
        long permitId = requested.get("id").asLong();
        assertThat(requested.get("status").asString()).isEqualTo("REQUESTED");
        assertThat(requested.get("reference").asString()).startsWith("PRM-");

        mockMvc.perform(post("/api/v1/permits/" + permitId + "/approve")
                        .header("Authorization", "Bearer " + world.managerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"note\":\"checked the file\"}"))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.blockers[*].code", hasItem("TRAINING_SITE_INDUCTION")))
                .andExpect(jsonPath("$.blockers[*].code", hasItem("TRAINING_RESTRICTED_AREA")));

        var audit = getJson(world.managerToken, "/api/v1/audit?entityType=PERMIT&entityId=" + permitId, status().isOk());
        assertThat(audit.get("items").toString()).contains("APPROVAL_BLOCKED");

        train(world.managerToken, visitorId, "SITE_INDUCTION", LocalDate.now().plusDays(20));
        mockMvc.perform(post("/api/v1/permits/" + permitId + "/approve")
                        .header("Authorization", "Bearer " + world.managerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"note\":\"induction only\"}"))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.blockers[*].code", hasItem("TRAINING_RESTRICTED_AREA")));

        train(world.managerToken, visitorId, "RESTRICTED_AREA", LocalDate.now().plusDays(20));
        var approved = postJson(world.managerToken, "/api/v1/permits/" + permitId + "/approve",
                java.util.Map.of("note", "Certificates cover the visit"), status().isOk());
        assertThat(approved.get("status").asString()).isEqualTo("APPROVED");
        assertThat(approved.get("decidedBy").asString()).contains("manager-");

        mockMvc.perform(post("/api/v1/permits/" + permitId + "/approve")
                        .header("Authorization", "Bearer " + world.managerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isConflict());
    }

    @Test
    void hostsOnlySeePermitsTheyHostAndCannotFileForSomeoneElse() throws Exception {
        World world = newWorld();
        long visitorId = visitor(world, "Lina");
        requestPermit(world.hostToken, world, visitorId, List.of(world.productionId), Instant.now().plus(3, ChronoUnit.HOURS));

        var own = getJson(world.hostToken, "/api/v1/permits?siteId=" + world.siteId, status().isOk());
        assertThat(own.get("totalElements").asInt()).isEqualTo(1);

        var otherHost = postJson(world.adminToken, "/api/v1/people", java.util.Map.of(
                "personType", "EMPLOYEE",
                "fullName", "Other Host " + world.suffix,
                "email", "other." + world.suffix + "@helios.example",
                "employeeNumber", "OTH-" + world.suffix,
                "company", "Helios Fabrication"), status().isCreated());
        mockMvc.perform(post("/api/v1/permits")
                        .header("Authorization", "Bearer " + world.hostToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "siteId": %d,
                                  "subjectId": %d,
                                  "hostId": %d,
                                  "purpose": "Should be refused",
                                  "validFrom": "%s",
                                  "validUntil": "%s",
                                  "zoneIds": [%d]
                                }
                                """.formatted(
                                world.siteId,
                                visitorId,
                                otherHost.get("id").asLong(),
                                Instant.now().toString(),
                                Instant.now().plus(2, ChronoUnit.HOURS).toString(),
                                world.lobbyId)))
                .andExpect(status().isForbidden());
    }

    @Test
    void rejectionRequiresANoteAndEmployeesAreNotPermitSubjects() throws Exception {
        World world = newWorld();
        long visitorId = visitor(world, "Maya");
        var permit = requestPermit(world.managerToken, world, visitorId, List.of(world.productionId),
                Instant.now().plus(5, ChronoUnit.HOURS));

        mockMvc.perform(post("/api/v1/permits/" + permit.get("id").asLong() + "/reject")
                        .header("Authorization", "Bearer " + world.managerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"note\":\"  \"}"))
                .andExpect(status().isBadRequest());

        var rejected = postJson(world.managerToken, "/api/v1/permits/" + permit.get("id").asLong() + "/reject",
                java.util.Map.of("note", "Visit no longer required"), status().isOk());
        assertThat(rejected.get("status").asString()).isEqualTo("REJECTED");

        mockMvc.perform(post("/api/v1/permits")
                        .header("Authorization", "Bearer " + world.managerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "siteId": %d,
                                  "subjectId": %d,
                                  "hostId": %d,
                                  "purpose": "Staff do not use visitor permits",
                                  "validFrom": "%s",
                                  "validUntil": "%s",
                                  "zoneIds": [%d]
                                }
                                """.formatted(
                                world.siteId,
                                world.hostPersonId,
                                world.hostPersonId,
                                Instant.now().toString(),
                                Instant.now().plus(2, ChronoUnit.HOURS).toString(),
                                world.lobbyId)))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.blockers[*].code", hasItem("SUBJECT_IS_EMPLOYEE")));
    }
}
