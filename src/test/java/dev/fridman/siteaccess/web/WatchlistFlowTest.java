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
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;

class WatchlistFlowTest extends AbstractIntegrationTest {

    @Test
    void denyBlocksApprovalUntilTheEntryIsLiftedAndThenBlocksTheGate() throws Exception {
        World world = newWorld();
        long visitorId = visitor(world, "Jonas");
        train(world.managerToken, visitorId, "SITE_INDUCTION", LocalDate.now().plusDays(40));
        var permit = requestPermit(world.hostToken, world, visitorId, List.of(world.productionId),
                Instant.now().plus(6, ChronoUnit.HOURS));

        var entry = postJson(world.managerToken, "/api/v1/watchlist", Map.of(
                "personId", visitorId,
                "siteId", world.siteId,
                "severity", "DENY",
                "reason", "Badge did not match the contractor list",
                "activeFrom", Instant.now().minus(1, ChronoUnit.HOURS).toString()), status().isCreated());

        mockMvc.perform(post("/api/v1/permits/" + permit.get("id").asLong() + "/approve")
                        .header("Authorization", "Bearer " + world.managerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"note\":\"try again\"}"))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.blockers[*].code", hasItem("WATCHLIST_DENY")));

        postJson(world.managerToken, "/api/v1/watchlist/" + entry.get("id").asLong() + "/deactivate",
                Map.of("note", "Identity confirmed with the host company"), status().isOk());
        var approved = postJson(world.managerToken, "/api/v1/permits/" + permit.get("id").asLong() + "/approve",
                Map.of("note", "Cleared"), status().isOk());
        assertThat(approved.get("status").asString()).isEqualTo("APPROVED");

        postJson(world.managerToken, "/api/v1/watchlist", Map.of(
                "personId", visitorId,
                "severity", "DENY",
                "reason", "New information after approval",
                "activeFrom", Instant.now().minusSeconds(30).toString()), status().isCreated());
        var denied = postJson(world.guardToken, "/api/v1/gates/check-in", Map.of(
                "permitReference", permit.get("reference").asString(),
                "gateName", "Gate B"), status().isOk());
        assertThat(denied.get("outcome").asString()).isEqualTo("DENIED");
        assertThat(denied.get("reasonCode").asString()).isEqualTo("WATCHLIST_DENY");

        var report = getJson(world.managerToken, "/api/v1/sites/" + world.siteId + "/gate-activity", status().isOk());
        assertThat(report.get("denialReasons").toString()).contains("WATCHLIST_DENY");
    }

    @Test
    void watchDoesNotBlockAndShowsOnTheLiveRoster() throws Exception {
        World world = newWorld();
        long visitorId = visitor(world, "Omar");
        train(world.managerToken, visitorId, "SITE_INDUCTION", LocalDate.now().plusDays(15));
        var permit = requestPermit(world.hostToken, world, visitorId, List.of(world.lobbyId),
                Instant.now().plus(4, ChronoUnit.HOURS));
        postJson(world.managerToken, "/api/v1/watchlist", Map.of(
                "personId", visitorId,
                "siteId", world.siteId,
                "severity", "WATCH",
                "reason", "Unescorted in a restricted corridor",
                "activeFrom", Instant.now().minus(2, ChronoUnit.DAYS).toString()), status().isCreated());

        var approved = postJson(world.managerToken, "/api/v1/permits/" + permit.get("id").asLong() + "/approve",
                Map.of("note", "Admit with scrutiny"), status().isOk());
        assertThat(approved.get("advisories").toString()).contains("Unescorted");

        postJson(world.guardToken, "/api/v1/gates/check-in", Map.of(
                "permitReference", permit.get("reference").asString(),
                "gateName", "Gate A",
                "zoneId", world.lobbyId), status().isOk());
        var roster = getJson(world.guardToken, "/api/v1/sites/" + world.siteId + "/on-site", status().isOk());
        assertThat(roster.get(0).get("watchSeverity").asString()).isEqualTo("WATCH");
        assertThat(roster.get(0).get("watchReason").asString()).contains("corridor");
    }
}
