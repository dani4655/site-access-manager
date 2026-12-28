package dev.fridman.siteaccess.audit.archive;

import dev.fridman.siteaccess.audit.AuditCanonicalSerializer;
import dev.fridman.siteaccess.audit.AuditChainStore;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
public class AuditArchiveSegmentStore {

    private final JdbcTemplate jdbc;

    public AuditArchiveSegmentStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional(readOnly = true)
    public List<AuditArchiveEntry> loadDay(Instant fromInclusive, Instant toExclusive) {
        return jdbc.query(connection -> {
            PreparedStatement statement = connection.prepareStatement("""
                    SELECT id, seq, occurred_at, actor_id, action, entity_type, entity_id, site_id,
                           detail, prev_hash, entry_hash
                    FROM audit_log
                    WHERE occurred_at >= ? AND occurred_at < ?
                    ORDER BY seq ASC
                    """);
            statement.setObject(1, OffsetDateTime.ofInstant(fromInclusive, ZoneOffset.UTC));
            statement.setObject(2, OffsetDateTime.ofInstant(toExclusive, ZoneOffset.UTC));
            return statement;
        }, (rows, rowNum) -> readEntry(rows));
    }

    @Transactional(readOnly = true)
    public String lastHashBefore(Instant fromExclusive) {
        List<String> hashes = jdbc.query(connection -> {
            PreparedStatement statement = connection.prepareStatement("""
                    SELECT entry_hash
                    FROM audit_log
                    WHERE occurred_at < ?
                    ORDER BY seq DESC
                    LIMIT 1
                    """);
            statement.setObject(1, OffsetDateTime.ofInstant(fromExclusive, ZoneOffset.UTC));
            return statement;
        }, (rows, rowNum) -> rows.getString("entry_hash"));
        if (hashes.isEmpty() || hashes.get(0) == null) {
            return AuditCanonicalSerializer.GENESIS_PREV_HASH;
        }
        return hashes.get(0);
    }

    private static AuditArchiveEntry readEntry(ResultSet rows) throws java.sql.SQLException {
        return new AuditArchiveEntry(
                rows.getLong("id"),
                rows.getLong("seq"),
                AuditChainStore.readInstant(rows, "occurred_at"),
                rows.getObject("actor_id", Long.class),
                rows.getString("action"),
                rows.getString("entity_type"),
                rows.getString("entity_id"),
                rows.getObject("site_id", Long.class),
                rows.getString("detail"),
                rows.getString("prev_hash"),
                rows.getString("entry_hash"));
    }
}
