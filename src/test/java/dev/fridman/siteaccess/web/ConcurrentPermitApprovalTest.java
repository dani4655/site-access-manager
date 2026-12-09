package dev.fridman.siteaccess.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import dev.fridman.siteaccess.domain.PermitStatus;
import dev.fridman.siteaccess.outbox.OutboxEventRepository;
import dev.fridman.siteaccess.outbox.SiteEventPayload;
import dev.fridman.siteaccess.repository.PermitRepository;
import dev.fridman.siteaccess.service.PermitService;
import dev.fridman.siteaccess.support.AbstractIntegrationTest;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;

class ConcurrentPermitApprovalTest extends AbstractIntegrationTest {

    @Autowired
    private OutboxEventRepository outbox;

    @Autowired
    private PermitRepository permits;

    @Test
    void oneApprovalWinsAndTheOtherConflictsWithoutAnOutboxRow() throws Exception {
        World world = newWorld();
        long visitorId = visitor(world, "Nils");
        train(world.managerToken, visitorId, "SITE_INDUCTION", LocalDate.now().plusDays(20));
        var requested = requestPermit(
                world.hostToken,
                world,
                visitorId,
                List.of(world.productionId),
                Instant.now().plus(6, ChronoUnit.HOURS));
        long permitId = requested.get("id").asLong();

        ExecutorService pool = Executors.newFixedThreadPool(2);
        PermitService.concurrentApprovalBarrier = new CyclicBarrier(2);
        try {
            Future<Integer> first = pool.submit(() -> approve(world.managerToken, permitId));
            Future<Integer> second = pool.submit(() -> approve(world.managerToken, permitId));
            int left = first.get(30, TimeUnit.SECONDS);
            int right = second.get(30, TimeUnit.SECONDS);
            assertThat(List.of(left, right)).containsExactlyInAnyOrder(200, 409);
        } finally {
            PermitService.concurrentApprovalBarrier = null;
            pool.shutdownNow();
        }

        var stored = permits.findById(permitId).orElseThrow();
        assertThat(stored.getStatus()).isEqualTo(PermitStatus.APPROVED);

        long approved = outbox.findByMessageKeyOrderByIdAsc(Long.toString(visitorId)).stream()
                .filter(row -> SiteEventPayload.PERMIT_APPROVED.equals(row.getEventType()))
                .count();
        assertThat(approved).isEqualTo(1);
    }

    private int approve(String token, long permitId) {
        try {
            var response = mockMvc.perform(post("/api/v1/permits/" + permitId + "/approve")
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"note\":\"Concurrent approval\"}"))
                    .andReturn()
                    .getResponse();
            int status = response.getStatus();
            if (status != 200 && status != 409) {
                throw new AssertionError("status " + status + " body " + response.getContentAsString());
            }
            return status;
        } catch (AssertionError error) {
            throw error;
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
    }
}
