package dev.fridman.siteaccess.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import tools.jackson.databind.JsonNode;
import dev.fridman.siteaccess.audit.AuditChainStore;
import dev.fridman.siteaccess.audit.AuditCheckpointService;
import dev.fridman.siteaccess.audit.AuditVerification;
import dev.fridman.siteaccess.support.AbstractIntegrationTest;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

class AuditIntegrityTest extends AbstractIntegrationTest {

    private static final int PARALLEL = 50;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private AuditCheckpointService checkpoints;

    @Autowired
    private AuditChainStore chain;

    @Autowired
    private PlatformTransactionManager transactions;

    @Autowired
    private DataSource dataSource;

    @Test
    void advisoryLockIsHeldUntilTheTransactionEnds() throws Exception {
        CountDownLatch holding = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Thread holder = new Thread(() -> new TransactionTemplate(transactions).executeWithoutResult(status -> {
            try {
                chain.lockAndReadHead();
            } catch (RuntimeException exception) {
                holding.countDown();
                throw exception;
            }
            holding.countDown();
            try {
                if (!release.await(10, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("lock holder timed out");
                }
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(exception);
            }
        }));
        holder.start();
        assertThat(holding.await(10, TimeUnit.SECONDS)).isTrue();
        boolean acquired;
        try (var connection = dataSource.getConnection();
                var statement = connection.createStatement();
                var rows = statement.executeQuery(
                        "SELECT pg_try_advisory_xact_lock(" + AuditChainStore.LOCK_CLASS + ", " + AuditChainStore.LOCK_OBJECT + ")")) {
            rows.next();
            acquired = rows.getBoolean(1);
            System.out.println("AUDIT_RESULT tryLockWhileHeld=" + acquired);
        }
        release.countDown();
        holder.join(10_000);
        assertThat(holder.isAlive()).isFalse();
        assertThat(acquired).isFalse();
    }

    @Test
    void tamperedDetailIsReportedAtThatSeq() throws Exception {
        World world = newWorld();
        long seq = auditSeq(world, "SITE_CREATED", Long.toString(world.siteId));
        String original = jdbc.queryForObject("SELECT detail FROM audit_log WHERE seq = ?", String.class, seq);
        assertThatThrownBy(() -> jdbc.update("UPDATE audit_log SET detail = ? WHERE seq = ?", "tampered", seq))
                .isInstanceOf(DataAccessException.class)
                .rootCause()
                .hasMessageContaining("audit_log is append-only");

        jdbc.execute("ALTER TABLE audit_log DISABLE TRIGGER audit_log_append_only");
        try {
            jdbc.update("UPDATE audit_log SET detail = ? WHERE seq = ?", "tampered-detail", seq);
            JsonNode broken = verify(world.adminToken);
            System.out.println("AUDIT_RESULT tamper " + broken);
            assertThat(broken.get("status").asString()).isEqualTo(AuditVerification.BROKEN);
            assertThat(broken.get("reason").asString()).isEqualTo(AuditVerification.HASH_MISMATCH);
            assertThat(broken.get("firstBrokenSeq").asLong()).isEqualTo(seq);
            assertThat(broken.get("entriesChecked").asLong()).isEqualTo(seq - 1);
            assertThat(gauge()).isEqualTo(0d);
        } finally {
            jdbc.update("UPDATE audit_log SET detail = ? WHERE seq = ?", original, seq);
            jdbc.execute("ALTER TABLE audit_log ENABLE TRIGGER audit_log_append_only");
        }
        JsonNode restored = verify(world.adminToken);
        System.out.println("AUDIT_RESULT tamper-restored " + restored);
        assertThat(restored.get("status").asString()).isEqualTo(AuditVerification.OK);
    }

    @Test
    void deletedRowIsReportedAsAGap() throws Exception {
        World world = newWorld();
        Map<String, Object> row = jdbc.queryForMap("""
                SELECT id, occurred_at, actor_id, action, entity_type, entity_id, site_id, detail,
                       seq, prev_hash, entry_hash
                FROM audit_log
                WHERE action = 'SITE_CREATED' AND entity_id = ?
                """, Long.toString(world.siteId));
        long seq = ((Number) row.get("seq")).longValue();
        long later = jdbc.queryForObject("SELECT COUNT(*) FROM audit_log WHERE seq > ?", Long.class, seq);
        assertThat(later).isPositive();

        jdbc.execute("ALTER TABLE audit_log DISABLE TRIGGER audit_log_append_only");
        boolean restored = false;
        try {
            jdbc.update("DELETE FROM audit_log WHERE seq = ?", seq);
            jdbc.execute("ALTER TABLE audit_log ENABLE TRIGGER audit_log_append_only");
            JsonNode broken = verify(world.adminToken);
            System.out.println("AUDIT_RESULT delete " + broken);
            assertThat(broken.get("status").asString()).isEqualTo(AuditVerification.BROKEN);
            assertThat(broken.get("reason").asString()).isEqualTo(AuditVerification.GAP);
            assertThat(broken.get("firstBrokenSeq").asLong()).isEqualTo(seq);
            assertThat(broken.get("entriesChecked").asLong()).isEqualTo(seq - 1);
            reinsert(row);
            restored = true;
        } finally {
            jdbc.execute("ALTER TABLE audit_log ENABLE TRIGGER audit_log_append_only");
            if (!restored) {
                reinsert(row);
            }
        }
        JsonNode restoredBody = verify(world.adminToken);
        System.out.println("AUDIT_RESULT delete-restored " + restoredBody);
        assertThat(restoredBody.get("status").asString()).isEqualTo(AuditVerification.OK);
    }

    @Test
    void forgedCheckpointIsReported() throws Exception {
        World world = newWorld();
        assertThat(checkpoints.writeIfDue(1, Duration.ofHours(1))).isTrue();
        assertThat(checkpoints.writeIfDue(1, Duration.ofHours(1))).isFalse();
        long head = jdbc.queryForObject("SELECT MAX(seq) FROM audit_log", Long.class);
        String signature = jdbc.queryForObject(
                "SELECT signature FROM audit_checkpoint WHERE head_seq = ?", String.class, head);
        JsonNode intact = verify(world.adminToken);
        System.out.println("AUDIT_RESULT checkpoint-before " + intact);
        assertThat(intact.get("status").asString()).isEqualTo(AuditVerification.OK);

        jdbc.execute("ALTER TABLE audit_checkpoint DISABLE TRIGGER audit_checkpoint_append_only");
        try {
            jdbc.update(
                    "UPDATE audit_checkpoint SET signature = ? WHERE head_seq = ?",
                    "0".repeat(64),
                    head);
            jdbc.execute("ALTER TABLE audit_checkpoint ENABLE TRIGGER audit_checkpoint_append_only");
            JsonNode broken = verify(world.adminToken);
            System.out.println("AUDIT_RESULT checkpoint " + broken);
            assertThat(broken.get("status").asString()).isEqualTo(AuditVerification.BROKEN);
            assertThat(broken.get("reason").asString()).isEqualTo(AuditVerification.CHECKPOINT_MISMATCH);
            assertThat(broken.get("firstBrokenSeq").asLong()).isEqualTo(head);
            assertThat(broken.get("entriesChecked").asLong()).isEqualTo(intact.get("entriesChecked").asLong());
            assertThat(gauge()).isEqualTo(0d);
        } finally {
            jdbc.execute("ALTER TABLE audit_checkpoint DISABLE TRIGGER audit_checkpoint_append_only");
            jdbc.update("UPDATE audit_checkpoint SET signature = ? WHERE head_seq = ?", signature, head);
            jdbc.execute("ALTER TABLE audit_checkpoint ENABLE TRIGGER audit_checkpoint_append_only");
        }
        JsonNode restored = verify(world.adminToken);
        System.out.println("AUDIT_RESULT checkpoint-restored " + restored);
        assertThat(restored.get("status").asString()).isEqualTo(AuditVerification.OK);
        assertThat(gauge()).isEqualTo(1d);
    }

    @Test
    void fiftyParallelCheckInsAndApprovalsDoNotForkTheChain() throws Exception {
        World world = newWorld();
        int half = PARALLEL / 2;
        List<String> references = new ArrayList<>();
        List<Long> requested = new ArrayList<>();
        for (int i = 0; i < PARALLEL; i++) {
            long visitorId = visitor(world, "Lane" + i);
            train(world.managerToken, visitorId, "SITE_INDUCTION", LocalDate.now().plusDays(20));
            var permit = requestPermit(
                    world.hostToken, world, visitorId, List.of(world.productionId), Instant.now().plus(6, ChronoUnit.HOURS));
            if (i < half) {
                postJson(world.managerToken, "/api/v1/permits/" + permit.get("id").asLong() + "/approve",
                        Map.of("note", "Ready " + i), status().isOk());
                references.add(permit.get("reference").asString());
            } else {
                requested.add(permit.get("id").asLong());
            }
        }

        ExecutorService pool = Executors.newFixedThreadPool(PARALLEL);
        CyclicBarrier barrier = new CyclicBarrier(PARALLEL);
        try {
            List<Future<String>> tasks = new ArrayList<>();
            for (int i = 0; i < half; i++) {
                String reference = references.get(i);
                tasks.add(pool.submit(() -> {
                    barrier.await(60, TimeUnit.SECONDS);
                    var admitted = postJson(world.guardToken, "/api/v1/gates/check-in", Map.of(
                            "permitReference", reference,
                            "gateName", "Gate A",
                            "zoneId", world.productionId), status().isOk());
                    return admitted.get("outcome").asString();
                }));
            }
            for (Long permitId : requested) {
                tasks.add(pool.submit(() -> {
                    barrier.await(60, TimeUnit.SECONDS);
                    int status = mockMvc.perform(MockMvcRequestBuilders.post("/api/v1/permits/" + permitId + "/approve")
                                    .header("Authorization", "Bearer " + world.managerToken)
                                    .contentType(MediaType.APPLICATION_JSON)
                                    .content("{\"note\":\"Parallel approval\"}"))
                            .andReturn()
                            .getResponse()
                            .getStatus();
                    if (status != 200) {
                        throw new AssertionError("approval status " + status + " for permit " + permitId);
                    }
                    return "APPROVED";
                }));
            }
            assertThat(tasks).hasSize(PARALLEL);
            for (Future<String> task : tasks) {
                String outcome = task.get(120, TimeUnit.SECONDS);
                assertThat(outcome).isIn("CHECKED_IN", "APPROVED");
            }
        } finally {
            pool.shutdownNow();
        }

        Map<String, Object> counts = jdbc.queryForMap("""
                SELECT COUNT(*) AS rows, COUNT(DISTINCT seq) AS distinct_seq,
                       MIN(seq) AS min_seq, MAX(seq) AS max_seq
                FROM audit_log
                """);
        long rows = ((Number) counts.get("rows")).longValue();
        long distinct = ((Number) counts.get("distinct_seq")).longValue();
        long min = ((Number) counts.get("min_seq")).longValue();
        long max = ((Number) counts.get("max_seq")).longValue();
        JsonNode verified = verify(world.adminToken);
        JsonNode alias = verifyAlias(world.adminToken);
        System.out.println("AUDIT_RESULT parallel " + verified
                + " rows=" + rows + " distinct=" + distinct + " min=" + min + " max=" + max);
        assertThat(verified.get("status").asString()).isEqualTo(AuditVerification.OK);
        assertThat(verified.get("entriesChecked").asLong()).isEqualTo(rows);
        assertThat(alias.get("entriesChecked").asLong()).isEqualTo(rows);
        assertThat(distinct).isEqualTo(rows);
        assertThat(max - min + 1).isEqualTo(rows);
        assertThat(gauge()).isEqualTo(1d);
    }

    @Test
    void verifyIsAdminOnly() throws Exception {
        World world = newWorld();
        mockMvc.perform(get("/api/v1/audit/verify")).andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/audit/verify")
                        .header("Authorization", "Bearer " + world.managerToken))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/audit/verify")
                        .header("Authorization", "Bearer " + world.guardToken))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/audit")
                        .header("Authorization", "Bearer " + world.managerToken))
                .andExpect(status().isOk());
        JsonNode body = verify(world.adminToken);
        assertThat(body.get("status").asString()).isEqualTo(AuditVerification.OK);
    }

    private JsonNode verify(String token) throws Exception {
        return getJson(token, "/api/v1/audit/verify", status().isOk());
    }

    private JsonNode verifyAlias(String token) throws Exception {
        return getJson(token, "/api/audit/verify", status().isOk());
    }

    private long auditSeq(World world, String action, String entityId) {
        return jdbc.queryForObject(
                "SELECT seq FROM audit_log WHERE action = ? AND entity_id = ?",
                Long.class,
                action,
                entityId);
    }

    private void reinsert(Map<String, Object> row) {
        Integer existing = jdbc.queryForObject(
                "SELECT COUNT(*) FROM audit_log WHERE seq = ?", Integer.class, row.get("seq"));
        if (existing != null && existing > 0) {
            return;
        }
        jdbc.update("""
                INSERT INTO audit_log (
                    id, occurred_at, actor_id, action, entity_type, entity_id, site_id, detail,
                    seq, prev_hash, entry_hash)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                row.get("id"),
                row.get("occurred_at"),
                row.get("actor_id"),
                row.get("action"),
                row.get("entity_type"),
                row.get("entity_id"),
                row.get("site_id"),
                row.get("detail"),
                row.get("seq"),
                row.get("prev_hash"),
                row.get("entry_hash"));
    }

    private double gauge() throws Exception {
        String body = mockMvc.perform(get("/actuator/metrics/audit.verification.result"))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
        return json.readTree(body).get("measurements").get(0).get("value").asDouble();
    }
}
