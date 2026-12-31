package dev.fridman.siteaccess.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.fridman.siteaccess.support.AbstractIntegrationTest;
import jakarta.persistence.EntityManagerFactory;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class CheckInStatementCountTest extends AbstractIntegrationTest {

    /**
     * One admitted check-in: the signed-in user, the permit graph, the person lock, the latest
     * movement, training, the watch list, then the gate, outbox, and audit inserts.
     */
    static final long CHECK_IN_STATEMENTS = 9;

    @Autowired
    EntityManagerFactory entityManagerFactory;

    @Test
    void admittedCheckInPreparesNineStatements() throws Exception {
        World world = newWorld();
        long visitorId = visitor(world, "Nia");
        train(world.managerToken, visitorId, "SITE_INDUCTION", LocalDate.now().plusDays(20));
        var permit = requestPermit(world.hostToken, world, visitorId, List.of(world.productionId),
                Instant.now().plus(6, ChronoUnit.HOURS));
        postJson(world.managerToken, "/api/v1/permits/" + permit.get("id").asLong() + "/approve",
                Map.of("note", "Ready"), status().isOk());

        Statistics statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        statistics.setStatisticsEnabled(true);
        try {
            statistics.clear();
            var admitted = postJson(world.guardToken, "/api/v1/gates/check-in", Map.of(
                    "permitReference", permit.get("reference").asString(),
                    "gateName", "Gate A",
                    "zoneId", world.productionId), status().isOk());
            assertThat(admitted.get("outcome").asString()).isEqualTo("CHECKED_IN");
            assertThat(statistics.getPrepareStatementCount()).isEqualTo(CHECK_IN_STATEMENTS);
        } finally {
            statistics.setStatisticsEnabled(false);
        }
    }
}
