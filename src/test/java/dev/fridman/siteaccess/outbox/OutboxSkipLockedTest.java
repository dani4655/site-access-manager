package dev.fridman.siteaccess.outbox;

import static org.assertj.core.api.Assertions.assertThat;

import dev.fridman.siteaccess.support.AbstractIntegrationTest;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

class OutboxSkipLockedTest extends AbstractIntegrationTest {

    @Autowired
    private OutboxEventRepository events;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private DataSource dataSource;

    @Autowired
    private PlatformTransactionManager transactions;

    @Test
    void lockByIdSkipsARowAnotherReplicaAlreadyHolds() throws Exception {
        Long id = insertPending();
        try (Connection holder = dataSource.getConnection()) {
            holder.setAutoCommit(false);
            try (PreparedStatement lock = holder.prepareStatement(
                    "SELECT id FROM outbox_event WHERE id = ? FOR UPDATE")) {
                lock.setLong(1, id);
                lock.executeQuery().close();
            }

            long started = System.nanoTime();
            Optional<OutboxEvent> claimed = new TransactionTemplate(transactions)
                    .execute(status -> events.lockById(id));
            long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);

            System.out.println("OUTBOX_SKIP_LOCKED claimed=" + claimed.isPresent() + " elapsedMs=" + elapsedMs);
            assertThat(claimed).isEmpty();
            assertThat(elapsedMs).isLessThan(2_000L);
            holder.rollback();
        }

        Optional<OutboxEvent> afterRelease = new TransactionTemplate(transactions)
                .execute(status -> events.lockById(id));
        assertThat(afterRelease).isPresent();
        jdbc.update("DELETE FROM outbox_event WHERE id = ?", id);
    }

    private Long insertPending() {
        UUID eventId = UUID.randomUUID();
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        jdbc.update("""
                INSERT INTO outbox_event (
                    event_id, event_type, topic, message_key, payload, status, attempts, next_attempt_at, created_at)
                VALUES (?, 'gate.entry', 'site.gate-events', 'skip-locked', '{}'::jsonb, 'PENDING', 0, ?, ?)
                """, eventId, now, now);
        return jdbc.queryForObject("SELECT id FROM outbox_event WHERE event_id = ?", Long.class, eventId);
    }
}
