package dev.fridman.siteaccess.audit;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import org.hibernate.Session;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * SQL for the chain, executed on the persistence-context connection.
 *
 * <p>The advisory lock has to be taken on that connection, and the connection has to stay
 * checked out until the session closes ({@code hibernate.connection.handling_mode} is
 * {@code DELAYED_ACQUISITION_AND_HOLD}, which is {@code ON_CLOSE}). Spring closes that
 * session at the end of the business transaction. A separate JDBC connection
 * would run {@code pg_advisory_xact_lock} in its own transaction and release the lock when
 * that statement finished, before the audit insert committed.
 *
 * <p>The lock and the head read are two statements. Under READ COMMITTED, a statement that
 * waits on a lock keeps the snapshot from when the statement started. Reading the head in
 * the same statement as the lock would let a waiter append the seq the previous transaction
 * already committed.
 */
@Component
public class AuditChainStore {

    /**
     * Two-key advisory lock dedicated to the audit chain. It does not share a namespace with
     * row locks on person or permit.
     */
    public static final int LOCK_CLASS = 481001;
    public static final int LOCK_OBJECT = 1;

    private static final String LOCK = "SELECT pg_advisory_xact_lock(?, ?)";

    private static final String HEAD = """
            SELECT seq, entry_hash
            FROM audit_log
            ORDER BY seq DESC
            LIMIT 1
            """;

    @PersistenceContext
    private EntityManager entityManager;

    @Transactional(propagation = Propagation.MANDATORY)
    public Head lockAndReadHead() {
        return session().doReturningWork(connection -> {
            // The lock is its own statement. A waiter blocked inside the same statement as the
            // head read would keep the snapshot from before it acquired the lock and could
            // append a duplicate seq. The following read starts only after this session holds
            // the lock, so it sees the row the previous holder committed.
            try (PreparedStatement lock = connection.prepareStatement(LOCK)) {
                lock.setInt(1, LOCK_CLASS);
                lock.setInt(2, LOCK_OBJECT);
                try (ResultSet rows = lock.executeQuery()) {
                    if (!rows.next()) {
                        throw new SQLException("pg_advisory_xact_lock returned no row");
                    }
                }
            }
            try (PreparedStatement statement = connection.prepareStatement(HEAD);
                    ResultSet rows = statement.executeQuery()) {
                if (!rows.next()) {
                    return new Head(null, null);
                }
                return new Head(rows.getObject("seq", Long.class), rows.getString("entry_hash"));
            }
        });
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public Instant occurredAtOfSeq(long seq) {
        return session().doReturningWork(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT occurred_at FROM audit_log WHERE seq = ?")) {
                statement.setLong(1, seq);
                try (ResultSet rows = statement.executeQuery()) {
                    if (!rows.next()) {
                        return null;
                    }
                    return readInstant(rows, "occurred_at");
                }
            }
        });
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public List<StoredEntry> loadEntries() {
        return session().doReturningWork(connection -> {
            try (PreparedStatement statement = connection.prepareStatement("""
                    SELECT seq, occurred_at, actor_id, action, entity_type, entity_id, detail, prev_hash, entry_hash
                    FROM audit_log
                    ORDER BY seq ASC
                    """);
                    ResultSet rows = statement.executeQuery()) {
                List<StoredEntry> entries = new ArrayList<>();
                while (rows.next()) {
                    entries.add(new StoredEntry(
                            rows.getLong("seq"),
                            readInstant(rows, "occurred_at"),
                            rows.getObject("actor_id", Long.class),
                            rows.getString("action"),
                            rows.getString("entity_type"),
                            rows.getString("entity_id"),
                            rows.getString("detail"),
                            rows.getString("prev_hash"),
                            rows.getString("entry_hash")));
                }
                return entries;
            }
        });
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public List<StoredCheckpoint> loadCheckpoints() {
        return session().doReturningWork(connection -> {
            try (PreparedStatement statement = connection.prepareStatement("""
                    SELECT head_seq, head_hash, signature
                    FROM audit_checkpoint
                    ORDER BY head_seq ASC
                    """);
                    ResultSet rows = statement.executeQuery()) {
                List<StoredCheckpoint> checkpoints = new ArrayList<>();
                while (rows.next()) {
                    checkpoints.add(new StoredCheckpoint(
                            rows.getLong("head_seq"),
                            rows.getString("head_hash"),
                            rows.getString("signature"),
                            null));
                }
                return checkpoints;
            }
        });
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public StoredCheckpoint latestCheckpoint() {
        return session().doReturningWork(connection -> {
            try (PreparedStatement statement = connection.prepareStatement("""
                    SELECT head_seq, head_hash, signature, created_at
                    FROM audit_checkpoint
                    ORDER BY id DESC
                    LIMIT 1
                    """);
                    ResultSet rows = statement.executeQuery()) {
                if (!rows.next()) {
                    return null;
                }
                return new StoredCheckpoint(
                        rows.getLong("head_seq"),
                        rows.getString("head_hash"),
                        rows.getString("signature"),
                        readInstant(rows, "created_at"));
            }
        });
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public boolean checkpointExists(long headSeq) {
        return session().doReturningWork(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT COUNT(*) FROM audit_checkpoint WHERE head_seq = ?")) {
                statement.setLong(1, headSeq);
                try (ResultSet rows = statement.executeQuery()) {
                    rows.next();
                    return rows.getInt(1) > 0;
                }
            }
        });
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void insertCheckpoint(long headSeq, String headHash, String signature, Instant createdAt) {
        session().doWork(connection -> {
            try (PreparedStatement statement = connection.prepareStatement("""
                    INSERT INTO audit_checkpoint (head_seq, head_hash, signature, created_at)
                    VALUES (?, ?, ?, ?)
                    """)) {
                statement.setLong(1, headSeq);
                statement.setString(2, headHash);
                statement.setString(3, signature);
                statement.setObject(4, OffsetDateTime.ofInstant(createdAt, ZoneOffset.UTC));
                statement.executeUpdate();
            }
        });
    }

    private Session session() {
        return entityManager.unwrap(Session.class);
    }

    public static Instant readInstant(ResultSet rows, String column) throws SQLException {
        OffsetDateTime offset = rows.getObject(column, OffsetDateTime.class);
        if (offset != null) {
            return offset.toInstant();
        }
        Timestamp timestamp = rows.getTimestamp(column);
        if (timestamp == null) {
            return null;
        }
        return timestamp.toInstant();
    }

    public record Head(Long seq, String entryHash) {
        public boolean empty() {
            return seq == null;
        }
    }

    public record StoredEntry(
            long seq,
            Instant occurredAt,
            Long actorId,
            String action,
            String entityType,
            String entityId,
            String detail,
            String prevHash,
            String entryHash) {
    }

    public record StoredCheckpoint(long headSeq, String headHash, String signature, Instant createdAt) {
    }
}
