package dev.fridman.siteaccess.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.fridman.siteaccess.support.PostgresIntegrationTest;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationVersion;
import org.junit.jupiter.api.Test;

class AuditChainBackfillTest {

    private final AuditCanonicalSerializer serializer = new AuditCanonicalSerializer();

    @Test
    void existingRowsAreChainedInIdOrderAndThenFrozen() throws Exception {
        String database = "audit_chain_backfill";
        String adminUrl = PostgresIntegrationTest.POSTGRES.getJdbcUrl();
        String username = PostgresIntegrationTest.POSTGRES.getUsername();
        String password = PostgresIntegrationTest.POSTGRES.getPassword();
        String url = adminUrl.substring(0, adminUrl.lastIndexOf('/') + 1) + database;
        try (Connection connection = DriverManager.getConnection(adminUrl, username, password);
                Statement statement = connection.createStatement()) {
            statement.execute(
                    "SELECT pg_terminate_backend(pid) FROM pg_stat_activity WHERE datname = '" + database + "'");
            statement.execute("DROP DATABASE IF EXISTS " + database);
            statement.execute("CREATE DATABASE " + database);
        }

        Flyway.configure()
                .dataSource(url, username, password)
                .locations("classpath:db/migration")
                .target(MigrationVersion.fromVersion("4"))
                .load()
                .migrate();

        try (Connection connection = DriverManager.getConnection(url, username, password);
                Statement statement = connection.createStatement()) {
            statement.execute("""
                    INSERT INTO audit_log (occurred_at, action, entity_type, entity_id, detail) VALUES
                    (TIMESTAMPTZ '2026-04-02T00:00:00Z', 'SITE_CREATED', 'SITE', '1', 'first'),
                    (TIMESTAMPTZ '2026-04-01T00:00:00Z', 'ZONE_CREATED', 'ZONE', '2', '{"b":1,"a":2}')
                    """);
        }

        Flyway.configure()
                .dataSource(url, username, password)
                .locations("classpath:db/migration")
                .load()
                .migrate();

        try (Connection connection = DriverManager.getConnection(url, username, password);
                Statement statement = connection.createStatement();
                ResultSet rows = statement.executeQuery("""
                        SELECT seq, occurred_at, action, detail, prev_hash, entry_hash
                        FROM audit_log
                        ORDER BY seq
                        """)) {
            List<ChainRow> chain = new ArrayList<>();
            while (rows.next()) {
                chain.add(new ChainRow(
                        rows.getLong("seq"),
                        rows.getObject("occurred_at", java.time.OffsetDateTime.class).toInstant(),
                        rows.getString("action"),
                        rows.getString("detail"),
                        rows.getString("prev_hash"),
                        rows.getString("entry_hash")));
            }
            assertThat(chain).hasSize(2);
            assertThat(chain.get(0).action()).isEqualTo("SITE_CREATED");
            assertThat(chain.get(1).action()).isEqualTo("ZONE_CREATED");
            assertThat(chain.get(1).occurredAt()).isBefore(chain.get(0).occurredAt());

            String firstHash = serializer.entryHash(new AuditChainRecord(
                    1, chain.get(0).occurredAt(), null, "SITE_CREATED", "SITE", "1", "first",
                    AuditCanonicalSerializer.GENESIS_PREV_HASH));
            String secondHash = serializer.entryHash(new AuditChainRecord(
                    2, chain.get(1).occurredAt(), null, "ZONE_CREATED", "ZONE", "2", "{\"b\":1,\"a\":2}", firstHash));
            assertThat(chain.get(0).prevHash()).isEqualTo(AuditCanonicalSerializer.GENESIS_PREV_HASH);
            assertThat(chain.get(0).entryHash()).isEqualTo(firstHash);
            assertThat(chain.get(1).prevHash()).isEqualTo(firstHash);
            assertThat(chain.get(1).entryHash()).isEqualTo(secondHash);
            assertThat(secondHash).isEqualTo(serializer.entryHash(new AuditChainRecord(
                    2, chain.get(1).occurredAt(), null, "ZONE_CREATED", "ZONE", "2", "{\"a\":2,\"b\":1}", firstHash)));
        }

        try (Connection connection = DriverManager.getConnection(url, username, password);
                Statement statement = connection.createStatement();
                ResultSet nullable = statement.executeQuery("""
                        SELECT is_nullable FROM information_schema.columns
                        WHERE table_name = 'audit_log' AND column_name = 'entry_hash'
                        """)) {
            assertThat(nullable.next()).isTrue();
            assertThat(nullable.getString(1)).isEqualTo("NO");
        }

        assertThatThrownBy(() -> {
            try (Connection connection = DriverManager.getConnection(url, username, password);
                    Statement statement = connection.createStatement()) {
                statement.executeUpdate("UPDATE audit_log SET detail = 'changed' WHERE seq = 1");
            }
        }).hasMessageContaining("audit_log is append-only");

        assertThatThrownBy(() -> {
            try (Connection connection = DriverManager.getConnection(url, username, password);
                    Statement statement = connection.createStatement()) {
                statement.executeUpdate("DELETE FROM audit_log WHERE seq = 1");
            }
        }).hasMessageContaining("audit_log is append-only");
    }

    private record ChainRow(
            long seq, Instant occurredAt, String action, String detail, String prevHash, String entryHash) {
    }
}
