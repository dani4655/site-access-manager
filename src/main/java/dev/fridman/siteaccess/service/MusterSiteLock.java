package dev.fridman.siteaccess.service;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import org.hibernate.Session;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Serializes muster triggers for one site. The lock is taken on the persistence-context
 * connection, the same way the audit chain lock is, so it is held until the trigger
 * transaction commits or rolls back.
 *
 * <p>Gate check-in and check-out do not take this lock. The trigger transaction runs at
 * {@code REPEATABLE READ}, so the roster snapshot is the committed gate log as of the
 * first statement (this lock). Concurrent gate writes after that instant are outside the
 * snapshot.
 */
@Component
public class MusterSiteLock {

    public static final int LOCK_CLASS = 481002;

    private static final String LOCK = "SELECT pg_advisory_xact_lock(?, ?)";

    @PersistenceContext
    private EntityManager entityManager;

    @Transactional(propagation = Propagation.MANDATORY)
    public void lockSite(long siteId) {
        int objectKey = siteLockKey(siteId);
        entityManager.unwrap(Session.class).doWork(connection -> {
            try (PreparedStatement lock = connection.prepareStatement(LOCK)) {
                lock.setInt(1, LOCK_CLASS);
                lock.setInt(2, objectKey);
                try (ResultSet rows = lock.executeQuery()) {
                    if (!rows.next()) {
                        throw new SQLException("pg_advisory_xact_lock returned no row");
                    }
                }
            }
        });
    }

    static int siteLockKey(long siteId) {
        if (siteId >= Integer.MIN_VALUE && siteId <= Integer.MAX_VALUE) {
            return (int) siteId;
        }
        return Long.hashCode(siteId);
    }
}
