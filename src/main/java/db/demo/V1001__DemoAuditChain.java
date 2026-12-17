package db.demo;

import dev.fridman.siteaccess.audit.AuditCanonicalSerializer;
import dev.fridman.siteaccess.audit.AuditChainRecord;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.time.OffsetDateTime;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

/**
 * The campus story rows that used to be inserted by {@code V1000__demo.sql}. They are inserted
 * here so each one gets a hash-chain sequence. The people named in the detail text are the
 * fictional campus seed.
 */
public class V1001__DemoAuditChain extends BaseJavaMigration {

    private static final String[] INTERVALS = {
        "3 hours",
        "90 minutes",
        "40 minutes",
        "1 day",
        "5 days",
        "3 hours"
    };

    private final AuditCanonicalSerializer serializer = new AuditCanonicalSerializer();

    @Override
    public void migrate(Context context) throws Exception {
        Connection connection = context.getConnection();
        Instant[] occurredAt = timestamps(connection);
        Row[] rows = {
            new Row(4L, "PERMIT_REQUESTED", "PERMIT", "1", 1L, "subject=Omar Haddad", occurredAt[0]),
            new Row(2L, "PERMIT_APPROVED", "PERMIT", "1", 1L, "WATCH: extra scrutiny", occurredAt[1]),
            new Row(3L, "GATE_CHECK_IN", "GATE_EVENT", "1", 1L, "gate=Gate A", occurredAt[2]),
            new Row(2L, "PERMIT_REJECTED", "PERMIT", "2", 1L, "SITE_INDUCTION expired", occurredAt[3]),
            new Row(2L, "WATCHLIST_ADDED", "WATCHLIST", "2", null, "DENY Jonas Berg", occurredAt[4]),
            new Row(3L, "GATE_DENIED", "GATE_EVENT", "2", 1L, "WATCHLIST_DENY", occurredAt[5])
        };
        String prevHash = AuditCanonicalSerializer.GENESIS_PREV_HASH;
        try (PreparedStatement insert = connection.prepareStatement("""
                INSERT INTO audit_log (
                    id, occurred_at, actor_id, action, entity_type, entity_id, site_id, detail,
                    seq, prev_hash, entry_hash)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """)) {
            for (int i = 0; i < rows.length; i++) {
                long seq = i + 1L;
                Row row = rows[i];
                String entryHash = serializer.entryHash(new AuditChainRecord(
                        seq,
                        row.occurredAt(),
                        row.actorId(),
                        row.action(),
                        row.entityType(),
                        row.entityId(),
                        row.detail(),
                        prevHash));
                insert.setLong(1, seq);
                insert.setObject(2, OffsetDateTime.ofInstant(row.occurredAt(), java.time.ZoneOffset.UTC));
                insert.setLong(3, row.actorId());
                insert.setString(4, row.action());
                insert.setString(5, row.entityType());
                insert.setString(6, row.entityId());
                if (row.siteId() == null) {
                    insert.setNull(7, Types.BIGINT);
                } else {
                    insert.setLong(7, row.siteId());
                }
                insert.setString(8, row.detail());
                insert.setLong(9, seq);
                insert.setString(10, prevHash);
                insert.setString(11, entryHash);
                insert.executeUpdate();
                prevHash = entryHash;
            }
        }
        try (PreparedStatement sequence = connection.prepareStatement(
                "SELECT setval('audit_log_id_seq', (SELECT MAX(id) FROM audit_log))")) {
            sequence.execute();
        }
    }

    private static Instant[] timestamps(Connection connection) throws SQLException {
        StringBuilder sql = new StringBuilder("SELECT ");
        for (int i = 0; i < INTERVALS.length; i++) {
            if (i > 0) {
                sql.append(", ");
            }
            sql.append("now() - interval '").append(INTERVALS[i]).append("'");
        }
        Instant[] values = new Instant[INTERVALS.length];
        try (PreparedStatement statement = connection.prepareStatement(sql.toString());
                ResultSet result = statement.executeQuery()) {
            if (!result.next()) {
                throw new SQLException("Demo audit timestamps were not returned");
            }
            for (int i = 0; i < INTERVALS.length; i++) {
                OffsetDateTime offset = result.getObject(i + 1, OffsetDateTime.class);
                values[i] = offset != null
                        ? offset.toInstant()
                        : result.getTimestamp(i + 1, java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC")))
                                .toInstant();
            }
        }
        return values;
    }

    private record Row(
            Long actorId,
            String action,
            String entityType,
            String entityId,
            Long siteId,
            String detail,
            Instant occurredAt) {
    }
}
