package dev.fridman.siteaccess.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import tools.jackson.databind.JsonNode;
import dev.fridman.siteaccess.support.AbstractIntegrationTest;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.BatchPreparedStatementSetter;
import org.springframework.jdbc.core.JdbcTemplate;

class MusterSnapshotTimingTest extends AbstractIntegrationTest {

    private static final int HEADCOUNT = 800;

    @Autowired
    private JdbcTemplate jdbc;

    @Test
    void triggerSnapshotsAFewHundredPeople() throws Exception {
        World world = newWorld();
        Long guardId = jdbc.queryForObject(
                "select id from app_user where role = 'GUARD' order by id desc limit 1", Long.class);
        Instant now = Instant.now();
        List<Long> personIds = new ArrayList<>(HEADCOUNT);
        for (int i = 0; i < HEADCOUNT; i++) {
            Long personId = jdbc.queryForObject(
                    """
                    insert into person (person_type, full_name, company, active, created_at)
                    values ('VISITOR', ?, 'Example Vendors', true, ?)
                    returning id
                    """,
                    Long.class,
                    "Muster Headcount " + world.suffix + "-" + i,
                    Timestamp.from(now));
            personIds.add(personId);
        }
        jdbc.batchUpdate(
                """
                insert into gate_event (site_id, person_id, zone_id, event_type, gate_name, occurred_at, recorded_by_id)
                values (?, ?, ?, 'CHECK_IN', 'Gate A', ?, ?)
                """,
                new BatchPreparedStatementSetter() {
                    @Override
                    public void setValues(PreparedStatement ps, int i) throws SQLException {
                        ps.setLong(1, world.siteId);
                        ps.setLong(2, personIds.get(i));
                        ps.setLong(3, world.productionId);
                        ps.setTimestamp(4, Timestamp.from(now));
                        ps.setLong(5, guardId);
                    }

                    @Override
                    public int getBatchSize() {
                        return personIds.size();
                    }
                });

        long started = System.nanoTime();
        JsonNode muster = postJson(world.managerToken, "/api/v1/sites/" + world.siteId + "/musters",
                Map.of("reason", "Timed snapshot"), status().isCreated());
        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);

        System.out.println("muster-snapshot measured headcount=" + HEADCOUNT
                + " triggerToSnapshotMs=" + elapsedMs
                + " totalHeadcount=" + muster.get("totalHeadcount").asInt()
                + " missing=" + muster.get("summary").get("missing").asLong());
        assertThat(muster.get("totalHeadcount").asInt()).isEqualTo(HEADCOUNT);
        assertThat(muster.get("summary").get("missing").asLong()).isEqualTo(HEADCOUNT);
        assertThat(muster.get("entries")).hasSize(HEADCOUNT);
    }
}
