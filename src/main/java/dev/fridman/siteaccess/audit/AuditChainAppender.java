package dev.fridman.siteaccess.audit;

import dev.fridman.siteaccess.domain.AuditLog;
import dev.fridman.siteaccess.domain.UserAccount;
import jakarta.persistence.EntityManager;
import jakarta.persistence.OptimisticLockException;
import jakarta.persistence.PersistenceContext;
import lombok.RequiredArgsConstructor;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Assigns {@code seq}, {@code prev_hash}, and {@code entry_hash} under {@code pg_advisory_xact_lock}.
 *
 * <p>The lock is held until the surrounding transaction commits or rolls back, so two business
 * transactions cannot both read the same head and append two different successors. A sentinel
 * head row was the alternative ({@code SELECT ... FOR UPDATE}). It needs a seed row, and the
 * first append has nothing to lock. The advisory lock works on an empty chain and does not add
 * a writable row of its own. Expiry can append several rows in one transaction; the lock is
 * reentrant, and each insert is flushed before the next head read.
 */
@Component
@RequiredArgsConstructor
public class AuditChainAppender {

    private final AuditChainStore store;
    private final AuditCanonicalSerializer serializer;

    @PersistenceContext
    private EntityManager entityManager;

    @Transactional(propagation = Propagation.MANDATORY)
    public void stamp(AuditLog log) {
        if (log.getOccurredAt() == null || log.getAction() == null || log.getEntityType() == null) {
            throw new IllegalStateException("Audit row is missing occurredAt, action, or entityType");
        }
        UserAccount actor = log.getActor();
        if (actor != null && actor.getId() == null) {
            throw new IllegalStateException("Audit actor must be persisted before it is chained");
        }
        flushPending();
        AuditChainStore.Head head = store.lockAndReadHead();
        long seq = head.empty() ? 1L : head.seq() + 1L;
        String prevHash = head.empty() ? AuditCanonicalSerializer.GENESIS_PREV_HASH : head.entryHash();
        String entryHash = serializer.entryHash(new AuditChainRecord(
                seq,
                log.getOccurredAt(),
                actor == null ? null : actor.getId(),
                log.getAction(),
                log.getEntityType(),
                log.getEntityId(),
                log.getDetail(),
                prevHash));
        log.setSeq(seq);
        log.setPrevHash(prevHash);
        log.setEntryHash(entryHash);
    }

    /**
     * Prior inserts in this transaction, including an audit row appended a moment ago, have to
     * be visible to the head read. Flushing the persistence context also writes a permit version
     * bump. A stale version is the same conflict the request used to see at commit, so it is
     * translated to the exception the API already maps to HTTP 409.
     */
    private void flushPending() {
        try {
            entityManager.flush();
        } catch (OptimisticLockException exception) {
            throw new ObjectOptimisticLockingFailureException(
                    exception.getMessage() == null ? "Optimistic lock failed" : exception.getMessage(),
                    exception);
        }
    }
}
