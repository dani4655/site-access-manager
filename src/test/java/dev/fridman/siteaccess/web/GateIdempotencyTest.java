package dev.fridman.siteaccess.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import tools.jackson.databind.JsonNode;
import dev.fridman.siteaccess.domain.GateEventType;
import dev.fridman.siteaccess.outbox.OutboxEventRepository;
import dev.fridman.siteaccess.outbox.SiteEventPayload;
import dev.fridman.siteaccess.repository.GateEventRepository;
import dev.fridman.siteaccess.service.ProtectionMetrics;
import dev.fridman.siteaccess.support.AbstractIntegrationTest;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;

class GateIdempotencyTest extends AbstractIntegrationTest {

    private static final int PARALLEL_CHECK_INS = 8;

    @Autowired
    GateEventRepository gateEvents;

    @Autowired
    OutboxEventRepository outbox;

    @Autowired
    MeterRegistry meters;

    @Test
    void parallelIdenticalCheckInsWriteOneEventAndOneOutboxRow() throws Exception {
        Ready ready = readyVisitor("Nia");
        String body = checkInBody(ready, "Gate A", null);
        String key = "parallel-" + ready.world().suffix;
        double replaysBefore = total(ProtectionMetrics.REPLAYS);

        ExecutorService pool = Executors.newFixedThreadPool(PARALLEL_CHECK_INS);
        CyclicBarrier barrier = new CyclicBarrier(PARALLEL_CHECK_INS);
        try {
            List<Future<MvcResult>> futures = new ArrayList<>();
            for (int i = 0; i < PARALLEL_CHECK_INS; i++) {
                futures.add(pool.submit(() -> postGate(ready.world().guardToken, "/api/v1/gates/check-in", key, body, barrier)));
            }
            List<MvcResult> results = new ArrayList<>();
            for (Future<MvcResult> future : futures) {
                results.add(future.get(30, TimeUnit.SECONDS));
            }
            Set<Long> eventIds = new HashSet<>();
            int ok = 0;
            for (MvcResult result : results) {
                assertThat(result.getResponse().getStatus()).isEqualTo(200);
                ok++;
                JsonNode payload = json.readTree(result.getResponse().getContentAsString());
                assertThat(payload.get("outcome").asString()).isEqualTo("CHECKED_IN");
                eventIds.add(payload.get("event").get("id").asLong());
            }
            long checkIns = gateEvents.countByPerson_IdAndEventType(ready.visitorId(), GateEventType.CHECK_IN);
            long denials = gateEvents.countByPerson_IdAndEventType(ready.visitorId(), GateEventType.DENIED);
            long outboxRows = outboxRows(ready.visitorId(), SiteEventPayload.GATE_ENTRY);
            double replays = total(ProtectionMetrics.REPLAYS) - replaysBefore;
            System.out.println("parallel-check-in measured requests=" + PARALLEL_CHECK_INS
                    + " http200=" + ok
                    + " distinctEventIds=" + eventIds.size()
                    + " checkInEvents=" + checkIns
                    + " denialEvents=" + denials
                    + " gateEntryOutboxRows=" + outboxRows
                    + " replays=" + replays);
            assertThat(eventIds).hasSize(1);
            assertThat(checkIns).isEqualTo(1);
            assertThat(denials).isZero();
            assertThat(outboxRows).isEqualTo(1);
            assertThat(replays).isEqualTo(PARALLEL_CHECK_INS - 1);

            long eventId = eventIds.iterator().next();
            var audit = getJson(ready.world().managerToken,
                    "/api/v1/audit?action=GATE_CHECK_IN&entityId=" + eventId, status().isOk());
            assertThat(audit.get("totalElements").asInt()).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void sameKeyWithADifferentBodyIsRejectedAndDoesNotWriteAnotherEvent() throws Exception {
        Ready ready = readyVisitor("Ido");
        String key = "reuse-" + ready.world().suffix;
        String firstBody = checkInBody(ready, "Gate A", null);
        String otherBody = checkInBody(ready, "Gate B", "different note");

        MvcResult first = postGate(ready.world().guardToken, "/api/v1/gates/check-in", key, firstBody, null);
        assertThat(first.getResponse().getStatus()).isEqualTo(200);
        long eventId = json.readTree(first.getResponse().getContentAsString()).get("event").get("id").asLong();

        mockMvc.perform(post("/api/v1/gates/check-in")
                        .header("Authorization", "Bearer " + ready.world().guardToken)
                        .header(GateIdempotencyFilter.HEADER, key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(otherBody))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.blockers[0].code").value("IDEMPOTENCY_KEY_REUSED"));

        MvcResult replay = postGate(ready.world().guardToken, "/api/v1/gates/check-in", key, firstBody, null);
        assertThat(replay.getResponse().getStatus()).isEqualTo(200);
        assertThat(json.readTree(replay.getResponse().getContentAsString()).get("event").get("id").asLong()).isEqualTo(eventId);
        assertThat(gateEvents.countByPerson_IdAndEventType(ready.visitorId(), GateEventType.CHECK_IN)).isEqualTo(1);
        assertThat(outboxRows(ready.visitorId(), SiteEventPayload.GATE_ENTRY)).isEqualTo(1);
    }

    @Test
    void missingKeyKeepsTheCurrentCheckInBehaviour() throws Exception {
        Ready ready = readyVisitor("Noa");
        MvcResult admitted = mockMvc.perform(post("/api/v1/gates/check-in")
                        .header("Authorization", "Bearer " + ready.world().guardToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(checkInBody(ready, "Gate A", null)))
                .andExpect(status().isOk())
                .andReturn();
        assertThat(json.readTree(admitted.getResponse().getContentAsString()).get("outcome").asString()).isEqualTo("CHECKED_IN");
        assertThat(gateEvents.countByPerson_IdAndEventType(ready.visitorId(), GateEventType.CHECK_IN)).isEqualTo(1);
    }

    @Test
    void unauthenticatedKeyDoesNotConsumeTheClaim() throws Exception {
        Ready ready = readyVisitor("Rina");
        String key = "anon-" + ready.world().suffix;
        String body = checkInBody(ready, "Gate A", null);
        mockMvc.perform(post("/api/v1/gates/check-in")
                        .header(GateIdempotencyFilter.HEADER, key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isUnauthorized());

        MvcResult admitted = postGate(ready.world().guardToken, "/api/v1/gates/check-in", key, body, null);
        assertThat(admitted.getResponse().getStatus()).isEqualTo(200);
        assertThat(json.readTree(admitted.getResponse().getContentAsString()).get("outcome").asString()).isEqualTo("CHECKED_IN");
    }

    @Test
    void repeatedCheckOutWithTheSameKeyWritesOneExit() throws Exception {
        Ready ready = readyVisitor("Eli");
        MvcResult admitted = postGate(
                ready.world().guardToken, "/api/v1/gates/check-in", null, checkInBody(ready, "Gate A", null), null);
        assertThat(admitted.getResponse().getStatus()).isEqualTo(200);

        String key = "exit-" + ready.world().suffix;
        String body = json.writeValueAsString(Map.of(
                "personId", ready.visitorId(),
                "siteId", ready.world().siteId,
                "gateName", "Gate A"));
        String other = json.writeValueAsString(Map.of(
                "personId", ready.visitorId(),
                "siteId", ready.world().siteId,
                "gateName", "Gate B"));

        MvcResult first = postGate(ready.world().guardToken, "/api/v1/gates/check-out", key, body, null);
        MvcResult replay = postGate(ready.world().guardToken, "/api/v1/gates/check-out", key, body, null);
        assertThat(first.getResponse().getStatus()).isEqualTo(200);
        assertThat(replay.getResponse().getStatus()).isEqualTo(200);
        long eventId = json.readTree(first.getResponse().getContentAsString()).get("event").get("id").asLong();
        assertThat(json.readTree(replay.getResponse().getContentAsString()).get("event").get("id").asLong()).isEqualTo(eventId);
        assertThat(json.readTree(replay.getResponse().getContentAsString()).get("outcome").asString()).isEqualTo("CHECKED_OUT");

        mockMvc.perform(post("/api/v1/gates/check-out")
                        .header("Authorization", "Bearer " + ready.world().guardToken)
                        .header(GateIdempotencyFilter.HEADER, key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(other))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.blockers[0].code").value("IDEMPOTENCY_KEY_REUSED"));

        assertThat(gateEvents.countByPerson_IdAndEventType(ready.visitorId(), GateEventType.CHECK_OUT)).isEqualTo(1);
        assertThat(outboxRows(ready.visitorId(), SiteEventPayload.GATE_EXIT)).isEqualTo(1);
    }

    private Ready readyVisitor(String name) throws Exception {
        World world = newWorld();
        long visitorId = visitor(world, name);
        train(world.managerToken, visitorId, "SITE_INDUCTION", LocalDate.now().plusDays(20));
        var permit = requestPermit(world.hostToken, world, visitorId, List.of(world.productionId),
                Instant.now().plus(6, ChronoUnit.HOURS));
        postJson(world.managerToken, "/api/v1/permits/" + permit.get("id").asLong() + "/approve",
                Map.of("note", "Ready"), status().isOk());
        return new Ready(world, visitorId, permit.get("reference").asString());
    }

    private String checkInBody(Ready ready, String gateName, String note) throws Exception {
        Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("permitReference", ready.reference());
        body.put("gateName", gateName);
        body.put("zoneId", ready.world().productionId);
        if (note != null) {
            body.put("note", note);
        }
        return json.writeValueAsString(body);
    }

    private MvcResult postGate(String token, String path, String key, String body, CyclicBarrier barrier) {
        try {
            if (barrier != null) {
                barrier.await(15, TimeUnit.SECONDS);
            }
            var request = post(path)
                    .header("Authorization", "Bearer " + token)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(body);
            if (key != null) {
                request.header(GateIdempotencyFilter.HEADER, key);
            }
            return mockMvc.perform(request).andReturn();
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
    }

    private long outboxRows(long personId, String eventType) {
        return outbox.findByMessageKeyOrderByIdAsc(Long.toString(personId)).stream()
                .filter(row -> eventType.equals(row.getEventType()))
                .count();
    }

    private double total(String name) {
        return meters.find(name).counters().stream().mapToDouble(Counter::count).sum();
    }

    private record Ready(World world, long visitorId, String reference) {
    }
}
