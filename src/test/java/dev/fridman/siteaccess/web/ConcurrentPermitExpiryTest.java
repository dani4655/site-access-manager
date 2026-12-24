package dev.fridman.siteaccess.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.fridman.siteaccess.domain.AuditActions;
import dev.fridman.siteaccess.domain.Permit;
import dev.fridman.siteaccess.outbox.SiteEventPayload;
import dev.fridman.siteaccess.repository.PermitRepository;
import dev.fridman.siteaccess.service.PermitService;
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
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

class ConcurrentPermitExpiryTest extends AbstractIntegrationTest {

    private static final int PERMITS = 8;
    private static final int REPLICAS = 4;

    @Autowired
    private PermitRepository permits;

    @Autowired
    private PermitService permitService;

    @Autowired
    private JdbcTemplate jdbc;

    @Test
    void concurrentExpirySweepsDoNotDuplicateSideEffects() throws Exception {
        World world = newWorld();
        List<Long> permitIds = new ArrayList<>();
        List<Long> personIds = new ArrayList<>();
        for (int i = 0; i < PERMITS; i++) {
            long visitorId = visitor(world, "Expire" + i);
            train(world.managerToken, visitorId, "SITE_INDUCTION", LocalDate.now().plusDays(20));
            var permit = requestPermit(
                    world.hostToken, world, visitorId, List.of(world.lobbyId), Instant.now().plus(4, ChronoUnit.HOURS));
            postJson(world.managerToken, "/api/v1/permits/" + permit.get("id").asLong() + "/approve",
                    Map.of("note", "short visit"), status().isOk());
            Permit stored = permits.findById(permit.get("id").asLong()).orElseThrow();
            stored.setValidFrom(Instant.now().minus(3, ChronoUnit.HOURS));
            stored.setValidUntil(Instant.now().minus(1, ChronoUnit.MINUTES));
            permits.saveAndFlush(stored);
            permitIds.add(stored.getId());
            personIds.add(visitorId);
        }

        ExecutorService pool = Executors.newFixedThreadPool(REPLICAS);
        CyclicBarrier barrier = new CyclicBarrier(REPLICAS);
        List<Integer> expiredCounts = new ArrayList<>();
        try {
            List<Future<Integer>> tasks = new ArrayList<>();
            for (int i = 0; i < REPLICAS; i++) {
                tasks.add(pool.submit(() -> {
                    barrier.await(30, TimeUnit.SECONDS);
                    return permitService.expireDue();
                }));
            }
            for (Future<Integer> task : tasks) {
                expiredCounts.add(task.get(60, TimeUnit.SECONDS));
            }
        } finally {
            pool.shutdownNow();
        }

        int auditRows = 0;
        int outboxRows = 0;
        for (int i = 0; i < permitIds.size(); i++) {
            Long permitId = permitIds.get(i);
            String status = jdbc.queryForObject("SELECT status FROM permit WHERE id = ?", String.class, permitId);
            assertThat(status).isEqualTo("EXPIRED");
            Integer audits = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM audit_log WHERE action = ? AND entity_id = ?",
                    Integer.class,
                    AuditActions.PERMIT_EXPIRED,
                    Long.toString(permitId));
            Integer events = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM outbox_event WHERE event_type = ? AND message_key = ?",
                    Integer.class,
                    SiteEventPayload.PERMIT_EXPIRED,
                    Long.toString(personIds.get(i)));
            auditRows += audits == null ? 0 : audits;
            outboxRows += events == null ? 0 : events;
        }

        int claimed = expiredCounts.stream().mapToInt(Integer::intValue).sum();
        System.out.println("EXPIRY_RESULT replicaCounts=" + expiredCounts
                + " claimed=" + claimed
                + " auditRows=" + auditRows
                + " outboxRows=" + outboxRows);

        assertThat(expiredCounts).hasSize(REPLICAS);
        assertThat(claimed).isEqualTo(PERMITS);
        assertThat(auditRows).isEqualTo(PERMITS);
        assertThat(outboxRows).isEqualTo(PERMITS);
    }
}
