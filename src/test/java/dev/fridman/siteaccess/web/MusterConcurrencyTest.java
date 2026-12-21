package dev.fridman.siteaccess.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import dev.fridman.siteaccess.support.AbstractIntegrationTest;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.beans.factory.annotation.Autowired;

class MusterConcurrencyTest extends AbstractIntegrationTest {

    private static final int TRIGGER_THREADS = 8;
    private static final int CHECK_OFF_THREADS = 16;
    private static final int CHECK_OFF_PEOPLE = 64;

    @Autowired
    private JdbcTemplate jdbc;

    @Test
    void concurrentTriggersLeaveOneActiveMuster() throws Exception {
        World world = newWorld();
        ExecutorService pool = Executors.newFixedThreadPool(TRIGGER_THREADS);
        CyclicBarrier barrier = new CyclicBarrier(TRIGGER_THREADS);
        AtomicInteger created = new AtomicInteger();
        AtomicInteger conflicted = new AtomicInteger();
        try {
            List<Future<Integer>> tasks = new ArrayList<>();
            for (int i = 0; i < TRIGGER_THREADS; i++) {
                tasks.add(pool.submit(() -> {
                    barrier.await(30, TimeUnit.SECONDS);
                    int status = mockMvc.perform(post("/api/v1/sites/" + world.siteId + "/musters")
                                    .header("Authorization", "Bearer " + world.managerToken)
                                    .contentType(MediaType.APPLICATION_JSON)
                                    .content("{\"reason\":\"Concurrent alarm\"}"))
                            .andReturn()
                            .getResponse()
                            .getStatus();
                    if (status == 201) {
                        created.incrementAndGet();
                    } else if (status == 409) {
                        conflicted.incrementAndGet();
                    } else {
                        throw new AssertionError("unexpected trigger status " + status);
                    }
                    return status;
                }));
            }
            for (Future<Integer> task : tasks) {
                task.get(60, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }
        Integer active = jdbc.queryForObject(
                "select count(*) from muster_event where site_id = ? and status = 'ACTIVE'",
                Integer.class,
                world.siteId);
        System.out.println("muster-trigger measured threads=" + TRIGGER_THREADS
                + " created=" + created.get()
                + " conflicted=" + conflicted.get()
                + " active=" + active);
        assertThat(created.get()).isEqualTo(1);
        assertThat(conflicted.get()).isEqualTo(TRIGGER_THREADS - 1);
        assertThat(active).isEqualTo(1);
    }

    @Test
    void concurrentCheckOffsDoNotLoseUpdates() throws Exception {
        World world = newWorld();
        List<Long> people = new ArrayList<>();
        for (int i = 0; i < CHECK_OFF_PEOPLE; i++) {
            people.add(admit(world, "Roll" + i));
        }
        JsonNode muster = postJson(world.managerToken, "/api/v1/sites/" + world.siteId + "/musters",
                Map.of("reason", "Roll-call drill"), status().isCreated());
        long musterId = muster.get("id").asLong();
        assertThat(muster.get("totalHeadcount").asInt()).isEqualTo(CHECK_OFF_PEOPLE);

        ExecutorService pool = Executors.newFixedThreadPool(CHECK_OFF_THREADS);
        CyclicBarrier barrier = new CyclicBarrier(CHECK_OFF_THREADS);
        AtomicInteger successes = new AtomicInteger();
        long started = System.nanoTime();
        try {
            List<Future<Void>> tasks = new ArrayList<>();
            for (int thread = 0; thread < CHECK_OFF_THREADS; thread++) {
                tasks.add(pool.submit(() -> {
                    barrier.await(30, TimeUnit.SECONDS);
                    for (Long personId : people) {
                        int status = mockMvc.perform(post("/api/v1/sites/" + world.siteId + "/musters/" + musterId + "/check-off")
                                        .header("Authorization", "Bearer " + world.guardToken)
                                        .contentType(MediaType.APPLICATION_JSON)
                                        .content(json.writeValueAsString(Map.of(
                                                "personId", personId,
                                                "status", "ACCOUNTED_FOR",
                                                "musterPoint", "Assembly North"))))
                                .andReturn()
                                .getResponse()
                                .getStatus();
                        if (status != 200) {
                            throw new AssertionError("check-off status " + status + " for person " + personId);
                        }
                        successes.incrementAndGet();
                    }
                    return null;
                }));
            }
            for (Future<Void> task : tasks) {
                task.get(120, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }
        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);

        JsonNode view = getJson(world.guardToken, "/api/v1/sites/" + world.siteId + "/musters/" + musterId, status().isOk());
        Integer accounted = jdbc.queryForObject(
                "select count(*) from muster_roll_entry where muster_id = ? and status = 'ACCOUNTED_FOR'",
                Integer.class,
                musterId);
        Integer missing = jdbc.queryForObject(
                "select count(*) from muster_roll_entry where muster_id = ? and status = 'MISSING'",
                Integer.class,
                musterId);
        System.out.println("muster-check-off measured threads=" + CHECK_OFF_THREADS
                + " people=" + CHECK_OFF_PEOPLE
                + " requests=" + successes.get()
                + " accounted=" + accounted
                + " missing=" + missing
                + " summaryAccounted=" + view.get("summary").get("accounted").asLong()
                + " elapsedMs=" + elapsedMs);
        assertThat(successes.get()).isEqualTo(CHECK_OFF_THREADS * CHECK_OFF_PEOPLE);
        assertThat(accounted).isEqualTo(CHECK_OFF_PEOPLE);
        assertThat(missing).isZero();
        assertThat(view.get("summary").get("accounted").asLong()).isEqualTo(CHECK_OFF_PEOPLE);
        assertThat(view.get("summary").get("missing").asLong()).isZero();
        assertThat(view.get("totalHeadcount").asInt()).isEqualTo(CHECK_OFF_PEOPLE);
    }

    private long admit(World world, String name) throws Exception {
        long visitorId = visitor(world, name);
        train(world.managerToken, visitorId, "SITE_INDUCTION", LocalDate.now().plusDays(20));
        var permit = requestPermit(world.hostToken, world, visitorId, List.of(world.productionId),
                Instant.now().plus(6, ChronoUnit.HOURS));
        postJson(world.managerToken, "/api/v1/permits/" + permit.get("id").asLong() + "/approve",
                Map.of("note", "Ready"), status().isOk());
        postJson(world.guardToken, "/api/v1/gates/check-in", Map.of(
                "permitReference", permit.get("reference").asText(),
                "gateName", "Gate A",
                "zoneId", world.productionId), status().isOk());
        return visitorId;
    }
}
