package dev.fridman.siteaccess.audit.archive;

import dev.fridman.siteaccess.audit.AuditCanonicalSerializer;
import dev.fridman.siteaccess.audit.AuditChainRecord;
import java.util.List;

/**
 * Recomputes the audit hash chain across one archived JSONL segment and checks continuity
 * against the previous day's manifest.
 */
public final class AuditArchiveChainVerifier {

    private final AuditCanonicalSerializer serializer;

    public AuditArchiveChainVerifier() {
        this(new AuditCanonicalSerializer());
    }

    public AuditArchiveChainVerifier(AuditCanonicalSerializer serializer) {
        this.serializer = serializer;
    }

    public AuditArchiveVerification verify(
            AuditArchiveManifest manifest,
            byte[] gzippedSegment,
            AuditArchiveManifest previousManifest) {
        String actualSha = AuditArchiveJsonl.sha256(gzippedSegment);
        if (!actualSha.equals(manifest.sha256())) {
            return AuditArchiveVerification.broken(
                    manifest.date(),
                    manifest.recordCount(),
                    0L,
                    manifest.firstHash(),
                    manifest.lastHash(),
                    continuityLabel(previousManifest),
                    null,
                    null,
                    manifest.sha256(),
                    actualSha,
                    AuditArchiveVerification.CHECKSUM_MISMATCH);
        }
        List<AuditArchiveEntry> entries;
        try {
            entries = AuditArchiveJsonl.readGzip(gzippedSegment);
        } catch (IllegalArgumentException exception) {
            return AuditArchiveVerification.broken(
                    manifest.date(),
                    manifest.recordCount(),
                    0L,
                    manifest.firstHash(),
                    manifest.lastHash(),
                    continuityLabel(previousManifest),
                    null,
                    null,
                    null,
                    null,
                    exception.getMessage());
        }
        if (entries.size() != manifest.recordCount()) {
            return AuditArchiveVerification.broken(
                    manifest.date(),
                    manifest.recordCount(),
                    0L,
                    manifest.firstHash(),
                    manifest.lastHash(),
                    continuityLabel(previousManifest),
                    entries.isEmpty() ? null : entries.get(0).seq(),
                    entries.isEmpty() ? null : entries.get(0).id(),
                    Long.toString(manifest.recordCount()),
                    Integer.toString(entries.size()),
                    AuditArchiveVerification.COUNT_MISMATCH);
        }
        String continuity = checkContinuity(manifest, previousManifest);
        if (AuditArchiveVerification.CONTINUITY_BROKEN.equals(continuity)) {
            return AuditArchiveVerification.broken(
                    manifest.date(),
                    manifest.recordCount(),
                    0L,
                    manifest.firstHash(),
                    manifest.lastHash(),
                    continuity,
                    entries.isEmpty() ? null : entries.get(0).seq(),
                    entries.isEmpty() ? null : entries.get(0).id(),
                    previousManifest.lastHash(),
                    manifest.previousSegmentLastHash(),
                    AuditArchiveVerification.CONTINUITY_MISMATCH);
        }
        return verifyEntries(manifest, entries, continuity);
    }

    private AuditArchiveVerification verifyEntries(
            AuditArchiveManifest manifest, List<AuditArchiveEntry> entries, String continuity) {
        if (entries.isEmpty()) {
            if (!manifest.previousSegmentLastHash().equals(manifest.firstHash())
                    || !manifest.firstHash().equals(manifest.lastHash())) {
                return AuditArchiveVerification.broken(
                        manifest.date(),
                        0L,
                        0L,
                        manifest.firstHash(),
                        manifest.lastHash(),
                        continuity,
                        null,
                        null,
                        manifest.previousSegmentLastHash(),
                        manifest.lastHash(),
                        AuditArchiveVerification.MANIFEST_MISMATCH);
            }
            return AuditArchiveVerification.ok(
                    manifest.date(), 0L, manifest.firstHash(), manifest.lastHash(), continuity);
        }
        String expectedPrev = manifest.previousSegmentLastHash();
        long expectedSeq = entries.get(0).seq();
        for (int i = 0; i < entries.size(); i++) {
            AuditArchiveEntry entry = entries.get(i);
            if (entry.seq() != expectedSeq) {
                return brokenAt(manifest, continuity, i, entry, Long.toString(expectedSeq), Long.toString(entry.seq()),
                        AuditArchiveVerification.GAP);
            }
            if (!expectedPrev.equals(entry.prevHash())) {
                return brokenAt(manifest, continuity, i, entry, expectedPrev, entry.prevHash(),
                        AuditArchiveVerification.HASH_MISMATCH);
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
                return brokenAt(manifest, continuity, i, entry, recomputed, entry.entryHash(),
                        AuditArchiveVerification.HASH_MISMATCH);
            }
            expectedPrev = entry.entryHash();
            expectedSeq++;
        }
        AuditArchiveEntry first = entries.get(0);
        AuditArchiveEntry last = entries.get(entries.size() - 1);
        if (!manifest.firstHash().equals(first.entryHash()) || !manifest.lastHash().equals(last.entryHash())) {
            return AuditArchiveVerification.broken(
                    manifest.date(),
                    manifest.recordCount(),
                    entries.size(),
                    manifest.firstHash(),
                    manifest.lastHash(),
                    continuity,
                    first.seq(),
                    first.id(),
                    manifest.lastHash(),
                    last.entryHash(),
                    AuditArchiveVerification.MANIFEST_MISMATCH);
        }
        return AuditArchiveVerification.ok(
                manifest.date(), entries.size(), first.entryHash(), last.entryHash(), continuity);
    }

    private static AuditArchiveVerification brokenAt(
            AuditArchiveManifest manifest,
            String continuity,
            int verified,
            AuditArchiveEntry entry,
            String expected,
            String actual,
            String reason) {
        return AuditArchiveVerification.broken(
                manifest.date(),
                manifest.recordCount(),
                verified,
                manifest.firstHash(),
                manifest.lastHash(),
                continuity,
                entry.seq(),
                entry.id(),
                expected,
                actual,
                reason);
    }

    private static String checkContinuity(AuditArchiveManifest manifest, AuditArchiveManifest previous) {
        if (previous == null) {
            return AuditArchiveVerification.CONTINUITY_ABSENT;
        }
        if (previous.lastHash().equals(manifest.previousSegmentLastHash())) {
            return AuditArchiveVerification.CONTINUITY_OK;
        }
        return AuditArchiveVerification.CONTINUITY_BROKEN;
    }

    private static String continuityLabel(AuditArchiveManifest previous) {
        return previous == null
                ? AuditArchiveVerification.CONTINUITY_ABSENT
                : AuditArchiveVerification.CONTINUITY_OK;
    }
}
