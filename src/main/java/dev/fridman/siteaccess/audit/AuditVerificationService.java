package dev.fridman.siteaccess.audit;

import dev.fridman.siteaccess.config.AuditIntegrityProperties;
import dev.fridman.siteaccess.domain.Role;
import dev.fridman.siteaccess.security.CurrentUser;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class AuditVerificationService {

    private final AuditChainStore store;
    private final AuditCanonicalSerializer serializer;
    private final AuditIntegrityProperties properties;
    private final AuditVerificationMetrics metrics;
    private final CurrentUser currentUser;

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public AuditVerification verify() {
        if (currentUser.require().getRole() != Role.ADMIN) {
            throw new AccessDeniedException("Audit verification is limited to ADMIN");
        }
        AuditVerification result = checkChain();
        metrics.record(result);
        return result;
    }

    private AuditVerification checkChain() {
        List<AuditChainStore.StoredEntry> entries = store.loadEntries();
        long expectedSeq = 1L;
        String expectedPrev = AuditCanonicalSerializer.GENESIS_PREV_HASH;
        Map<Long, String> hashBySeq = new HashMap<>();
        for (AuditChainStore.StoredEntry entry : entries) {
            if (entry.seq() != expectedSeq) {
                return AuditVerification.broken(expectedSeq - 1, expectedSeq, AuditVerification.GAP);
            }
            if (!expectedPrev.equals(entry.prevHash())) {
                return AuditVerification.broken(expectedSeq - 1, entry.seq(), AuditVerification.HASH_MISMATCH);
            }
            String recomputed = serializer.entryHash(new AuditChainRecord(
                    entry.seq(),
                    entry.occurredAt(),
                    entry.actorId(),
                    entry.action(),
                    entry.entityType(),
                    entry.entityId(),
                    entry.detail(),
                    entry.prevHash()));
            if (!recomputed.equals(entry.entryHash())) {
                return AuditVerification.broken(expectedSeq - 1, entry.seq(), AuditVerification.HASH_MISMATCH);
            }
            hashBySeq.put(entry.seq(), entry.entryHash());
            expectedPrev = entry.entryHash();
            expectedSeq++;
        }
        long lastSeq = entries.isEmpty() ? 0L : entries.get(entries.size() - 1).seq();
        for (AuditChainStore.StoredCheckpoint checkpoint : store.loadCheckpoints()) {
            String anchored = hashBySeq.get(checkpoint.headSeq());
            if (anchored == null) {
                return AuditVerification.broken(lastSeq, checkpoint.headSeq(), AuditVerification.GAP);
            }
            if (!anchored.equals(checkpoint.headHash())) {
                return AuditVerification.broken(lastSeq, checkpoint.headSeq(), AuditVerification.CHECKPOINT_MISMATCH);
            }
            String signature = serializer.checkpointSignature(
                    properties.hmacKey(), checkpoint.headSeq(), checkpoint.headHash());
            if (!AuditHasher.constantTimeEquals(signature, checkpoint.signature())) {
                return AuditVerification.broken(
                        lastSeq, checkpoint.headSeq(), AuditVerification.CHECKPOINT_MISMATCH);
            }
        }
        return AuditVerification.ok(entries.size());
    }
}
