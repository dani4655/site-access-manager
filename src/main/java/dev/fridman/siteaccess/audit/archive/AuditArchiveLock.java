package dev.fridman.siteaccess.audit.archive;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.springframework.stereotype.Component;

/**
 * Session advisory lock so only one API replica exports a given night. The lock is not
 * transactional: the S3 upload sits outside the database transaction, and a transaction-scoped
 * lock would drop as soon as the segment read committed.
 */
@Component
public class AuditArchiveLock {

    public static final int LOCK_CLASS = 481003;
    public static final int LOCK_OBJECT = 1;

    private static final String TRY_LOCK = "SELECT pg_try_advisory_lock(?, ?)";
    private static final String UNLOCK = "SELECT pg_advisory_unlock(?, ?)";

    private final DataSource dataSource;

    public AuditArchiveLock(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    public <T> T tryWithLock(Supplier<T> work, T skipped) {
        try (Connection connection = dataSource.getConnection()) {
            if (!tryLock(connection)) {
                return skipped;
            }
            try {
                return work.get();
            } finally {
                unlock(connection);
            }
        } catch (SQLException exception) {
            throw new IllegalStateException("Could not take the audit archive lock", exception);
        }
    }

    private static boolean tryLock(Connection connection) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(TRY_LOCK)) {
            statement.setInt(1, LOCK_CLASS);
            statement.setInt(2, LOCK_OBJECT);
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()) {
                    throw new SQLException("pg_try_advisory_lock returned no row");
                }
                return rows.getBoolean(1);
            }
        }
    }

    private static void unlock(Connection connection) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(UNLOCK)) {
            statement.setInt(1, LOCK_CLASS);
            statement.setInt(2, LOCK_OBJECT);
            statement.executeQuery();
        }
    }
}
