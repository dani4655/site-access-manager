package db.migration;

import dev.fridman.siteaccess.audit.AuditCanonicalSerializer;
import dev.fridman.siteaccess.audit.AuditChainRecord;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

/**
 * Adds the hash chain to {@code audit_log} and backfills existing rows in {@code id} order,
 * which is the order they were inserted. The immutability triggers are created after the
 * backfill, because the backfill is an UPDATE.
 */
public class V5__AuditHashChain extends BaseJavaMigration {

    private final AuditCanonicalSerializer serializer = new AuditCanonicalSerializer();

    @Override
    public void migrate(Context context) throws Exception {
        Connection connection = context.getConnection();
        try (Statement statement = connection.createStatement()) {
            statement.execute("ALTER TABLE audit_log ADD COLUMN seq BIGINT");
            statement.execute("ALTER TABLE audit_log ADD COLUMN prev_hash VARCHAR(64)");
            statement.execute("ALTER TABLE audit_log ADD COLUMN entry_hash VARCHAR(64)");
        }
        backfill(connection);
        try (Statement statement = connection.createStatement()) {
            statement.execute("ALTER TABLE audit_log ALTER COLUMN seq SET NOT NULL");
            statement.execute("ALTER TABLE audit_log ALTER COLUMN prev_hash SET NOT NULL");
            statement.execute("ALTER TABLE audit_log ALTER COLUMN entry_hash SET NOT NULL");
            statement.execute("ALTER TABLE audit_log ADD CONSTRAINT audit_log_seq_unique UNIQUE (seq)");
            statement.execute("ALTER TABLE audit_log ADD CONSTRAINT audit_log_entry_hash_unique UNIQUE (entry_hash)");
            statement.execute(rejectFunction("audit_log_reject_mutation", "audit_log is append-only"));
            statement.execute("""
                    CREATE TRIGGER audit_log_append_only
                    BEFORE UPDATE OR DELETE ON audit_log
                    FOR EACH ROW EXECUTE FUNCTION audit_log_reject_mutation()
                    """);
            statement.execute("""
                    CREATE TRIGGER audit_log_no_truncate
                    BEFORE TRUNCATE ON audit_log
                    FOR EACH STATEMENT EXECUTE FUNCTION audit_log_reject_mutation()
                    """);
            statement.execute("""
                    CREATE TABLE audit_checkpoint (
                        id          BIGSERIAL PRIMARY KEY,
                        head_seq    BIGINT NOT NULL,
                        head_hash   VARCHAR(64) NOT NULL,
                        signature   VARCHAR(64) NOT NULL,
                        created_at  TIMESTAMPTZ NOT NULL,
                        CONSTRAINT audit_checkpoint_head_seq_unique UNIQUE (head_seq)
                    )
                    """);
            statement.execute(rejectFunction(
                    "audit_checkpoint_reject_mutation", "audit_checkpoint is append-only"));
            statement.execute("""
                    CREATE TRIGGER audit_checkpoint_append_only
                    BEFORE UPDATE OR DELETE ON audit_checkpoint
                    FOR EACH ROW EXECUTE FUNCTION audit_checkpoint_reject_mutation()
                    """);
            statement.execute("""
                    CREATE TRIGGER audit_checkpoint_no_truncate
                    BEFORE TRUNCATE ON audit_checkpoint
                    FOR EACH STATEMENT EXECUTE FUNCTION audit_checkpoint_reject_mutation()
                    """);
        }
    }

    private void backfill(Connection connection) throws SQLException {
        List<ExistingRow> rows = new ArrayList<>();
        try (PreparedStatement read = connection.prepareStatement("""
                SELECT id, occurred_at, actor_id, action, entity_type, entity_id, detail
                FROM audit_log
                ORDER BY id ASC
                """);
                ResultSet result = read.executeQuery()) {
            while (result.next()) {
                rows.add(new ExistingRow(
                        result.getLong("id"),
                        readInstant(result),
                        result.getObject("actor_id") == null ? null : result.getLong("actor_id"),
                        result.getString("action"),
                        result.getString("entity_type"),
                        result.getString("entity_id"),
                        result.getString("detail")));
            }
        }
        long seq = 0;
        String prevHash = AuditCanonicalSerializer.GENESIS_PREV_HASH;
        try (PreparedStatement write = connection.prepareStatement(
                "UPDATE audit_log SET seq = ?, prev_hash = ?, entry_hash = ? WHERE id = ?")) {
            for (ExistingRow row : rows) {
                seq++;
                String entryHash = serializer.entryHash(new AuditChainRecord(
                        seq,
                        row.occurredAt(),
                        row.actorId(),
                        row.action(),
                        row.entityType(),
                        row.entityId(),
                        row.detail(),
                        prevHash));
                write.setLong(1, seq);
                write.setString(2, prevHash);
                write.setString(3, entryHash);
                write.setLong(4, row.id());
                if (write.executeUpdate() != 1) {
                    throw new SQLException("Audit backfill did not update id " + row.id());
                }
                prevHash = entryHash;
            }
        }
    }

    private static Instant readInstant(ResultSet result) throws SQLException {
        OffsetDateTime offset = result.getObject("occurred_at", OffsetDateTime.class);
        if (offset != null) {
            return offset.toInstant();
        }
        Timestamp timestamp = result.getTimestamp("occurred_at");
        if (timestamp == null) {
            throw new SQLException("audit_log.occurred_at is null");
        }
        return timestamp.toInstant();
    }

    private static String rejectFunction(String name, String message) {
        return """
                CREATE FUNCTION %s()
                RETURNS trigger
                LANGUAGE plpgsql
                AS $$
                BEGIN
                    RAISE EXCEPTION '%s';
                END;
                $$
                """.formatted(name, message);
    }

    private record ExistingRow(
            long id,
            Instant occurredAt,
            Long actorId,
            String action,
            String entityType,
            String entityId,
            String detail) {
    }
}
