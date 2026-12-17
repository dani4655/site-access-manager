package dev.fridman.siteaccess.audit;

import dev.fridman.siteaccess.config.AuditIntegrityProperties;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AuditCheckpointService {

    private static final Logger log = LoggerFactory.getLogger(AuditCheckpointService.class);

    private final AuditChainStore store;
    private final AuditCanonicalSerializer serializer;
    private final AuditIntegrityProperties properties;
    private final Clock clock;

    public AuditCheckpointService(
            AuditChainStore store,
            AuditCanonicalSerializer serializer,
            AuditIntegrityProperties properties,
            Clock clock,
            Environment environment) {
        if (properties.hmacKey() == null || properties.hmacKey().isBlank()) {
            throw new IllegalStateException("app.audit.hmac-key must be set");
        }
        if (properties.checkpointEveryEntries() < 1) {
            throw new IllegalStateException("app.audit.checkpoint-every-entries must be at least 1");
        }
        if (properties.checkpointEvery() == null || properties.checkpointEvery().isZero()
                || properties.checkpointEvery().isNegative()) {
            throw new IllegalStateException("app.audit.checkpoint-every must be positive");
        }
        boolean prod = false;
        for (String profile : environment.getActiveProfiles()) {
            if ("prod".equals(profile)) {
                prod = true;
                break;
            }
        }
        if (prod && AuditIntegrityProperties.DEMO_HMAC_KEY.equals(properties.hmacKey())) {
            throw new IllegalStateException(
                    "AUDIT_HMAC_KEY must not be the demo default when the prod profile is active");
        }
        this.store = store;
        this.serializer = serializer;
        this.properties = properties;
        this.clock = clock;
    }

    /**
     * Writes a checkpoint of the current head when at least {@code everyEntries} new rows have
     * been appended since the previous checkpoint, or {@code every} has elapsed and the head has
     * moved. The same advisory lock as an append is held for this transaction, so the signed head
     * is a real successor and not a fork.
     */
    @Transactional
    public boolean writeIfDue(int everyEntries, Duration every) {
        AuditChainStore.Head head = store.lockAndReadHead();
        if (head.empty()) {
            return false;
        }
        AuditChainStore.StoredCheckpoint last = store.latestCheckpoint();
        long lastSeq = last == null ? 0L : last.headSeq();
        long since = head.seq() - lastSeq;
        if (since <= 0 || store.checkpointExists(head.seq())) {
            return false;
        }
        Instant anchor = last == null ? store.occurredAtOfSeq(1L) : last.createdAt();
        boolean countDue = since >= everyEntries;
        boolean timeDue = anchor != null && !clock.instant().isBefore(anchor.plus(every));
        if (!countDue && !timeDue) {
            return false;
        }
        insert(head);
        return true;
    }

    @Transactional
    public boolean writeIfDue() {
        return writeIfDue(properties.checkpointEveryEntries(), properties.checkpointEvery());
    }

    /** Signs the current head even when the schedule is not due. Used by tests and an operator. */
    @Transactional
    public boolean writeNow() {
        AuditChainStore.Head head = store.lockAndReadHead();
        if (head.empty() || store.checkpointExists(head.seq())) {
            return false;
        }
        insert(head);
        return true;
    }

    private void insert(AuditChainStore.Head head) {
        String signature = serializer.checkpointSignature(properties.hmacKey(), head.seq(), head.entryHash());
        store.insertCheckpoint(head.seq(), head.entryHash(), signature, AuditCanonicalSerializer.micros(clock.instant()));
        log.info("Signed audit checkpoint at seq {}", head.seq());
    }
}
