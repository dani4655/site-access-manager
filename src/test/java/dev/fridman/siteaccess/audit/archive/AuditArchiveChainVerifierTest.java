package dev.fridman.siteaccess.audit.archive;

import static org.assertj.core.api.Assertions.assertThat;

import dev.fridman.siteaccess.audit.AuditCanonicalSerializer;
import dev.fridman.siteaccess.audit.AuditChainRecord;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class AuditArchiveChainVerifierTest {

    private final AuditCanonicalSerializer serializer = new AuditCanonicalSerializer();
    private final AuditArchiveChainVerifier verifier = new AuditArchiveChainVerifier(serializer);

    @Test
    void intactSegmentVerifiesAndReportsHashes() {
        List<AuditArchiveEntry> day = chain(AuditCanonicalSerializer.GENESIS_PREV_HASH, 1, 3, "2026-12-20");
        Packed packed = pack(LocalDate.parse("2026-12-20"), day, AuditCanonicalSerializer.GENESIS_PREV_HASH);

        AuditArchiveVerification result = verifier.verify(packed.manifest(), packed.gzip(), null);

        assertThat(result.status()).isEqualTo(AuditArchiveVerification.OK);
        assertThat(result.recordCount()).isEqualTo(3);
        assertThat(result.verifiedRecordCount()).isEqualTo(3);
        assertThat(result.firstHash()).isEqualTo(day.get(0).entryHash());
        assertThat(result.lastHash()).isEqualTo(day.get(2).entryHash());
        assertThat(result.previousSegmentContinuity()).isEqualTo(AuditArchiveVerification.CONTINUITY_ABSENT);
        System.out.println("AUDIT_ARCHIVE_UNIT intact records=" + result.verifiedRecordCount()
                + " firstHash=" + result.firstHash() + " lastHash=" + result.lastHash());
    }

    @Test
    void consecutiveDaysChainThroughPreviousSegmentLastHash() {
        List<AuditArchiveEntry> day1 = chain(AuditCanonicalSerializer.GENESIS_PREV_HASH, 1, 2, "2026-12-20");
        Packed first = pack(LocalDate.parse("2026-12-20"), day1, AuditCanonicalSerializer.GENESIS_PREV_HASH);
        List<AuditArchiveEntry> day2 = chain(day1.get(1).entryHash(), 3, 2, "2026-12-21");
        Packed second = pack(LocalDate.parse("2026-12-21"), day2, first.manifest().lastHash());

        AuditArchiveVerification result = verifier.verify(second.manifest(), second.gzip(), first.manifest());

        assertThat(result.status()).isEqualTo(AuditArchiveVerification.OK);
        assertThat(result.previousSegmentContinuity()).isEqualTo(AuditArchiveVerification.CONTINUITY_OK);
        assertThat(result.verifiedRecordCount()).isEqualTo(2);
        System.out.println("AUDIT_ARCHIVE_UNIT continuity=" + result.previousSegmentContinuity()
                + " records=" + result.verifiedRecordCount());
    }

    @Test
    void brokenPreviousSegmentContinuityIsReported() {
        List<AuditArchiveEntry> day1 = chain(AuditCanonicalSerializer.GENESIS_PREV_HASH, 1, 1, "2026-12-20");
        Packed first = pack(LocalDate.parse("2026-12-20"), day1, AuditCanonicalSerializer.GENESIS_PREV_HASH);
        List<AuditArchiveEntry> day2 = chain(day1.get(0).entryHash(), 2, 1, "2026-12-21");
        Packed second = pack(LocalDate.parse("2026-12-21"), day2, "0".repeat(64));

        AuditArchiveVerification result = verifier.verify(second.manifest(), second.gzip(), first.manifest());

        assertThat(result.status()).isEqualTo(AuditArchiveVerification.BROKEN);
        assertThat(result.reason()).isEqualTo(AuditArchiveVerification.CONTINUITY_MISMATCH);
        assertThat(result.previousSegmentContinuity()).isEqualTo(AuditArchiveVerification.CONTINUITY_BROKEN);
        System.out.println("AUDIT_ARCHIVE_UNIT continuity-broken reason=" + result.reason());
    }

    @Test
    void modifiedGzipFailsTheManifestChecksum() {
        List<AuditArchiveEntry> day = chain(AuditCanonicalSerializer.GENESIS_PREV_HASH, 1, 2, "2026-12-20");
        Packed packed = pack(LocalDate.parse("2026-12-20"), day, AuditCanonicalSerializer.GENESIS_PREV_HASH);
        byte[] tampered = packed.gzip().clone();
        tampered[tampered.length - 1] ^= 0x01;

        AuditArchiveVerification result = verifier.verify(packed.manifest(), tampered, null);

        assertThat(result.status()).isEqualTo(AuditArchiveVerification.BROKEN);
        assertThat(result.reason()).isEqualTo(AuditArchiveVerification.CHECKSUM_MISMATCH);
        assertThat(result.expectedHash()).isEqualTo(packed.manifest().sha256());
        assertThat(result.actualHash()).isEqualTo(AuditArchiveJsonl.sha256(tampered));
        System.out.println("AUDIT_ARCHIVE_UNIT checksum-mismatch expected=" + result.expectedHash()
                + " actual=" + result.actualHash());
    }

    @Test
    void tamperedPayloadNamesTheFirstBrokenRecord() {
        List<AuditArchiveEntry> day = new ArrayList<>(
                chain(AuditCanonicalSerializer.GENESIS_PREV_HASH, 1, 3, "2026-12-20"));
        AuditArchiveEntry original = day.get(1);
        day.set(1, new AuditArchiveEntry(
                original.id(),
                original.seq(),
                original.occurredAt(),
                original.actorId(),
                original.action(),
                original.entityType(),
                original.entityId(),
                original.siteId(),
                "tampered-detail",
                original.prevHash(),
                original.entryHash()));
        Packed packed = pack(LocalDate.parse("2026-12-20"), day, AuditCanonicalSerializer.GENESIS_PREV_HASH);

        AuditArchiveVerification result = verifier.verify(packed.manifest(), packed.gzip(), null);

        assertThat(result.status()).isEqualTo(AuditArchiveVerification.BROKEN);
        assertThat(result.reason()).isEqualTo(AuditArchiveVerification.HASH_MISMATCH);
        assertThat(result.firstBrokenSeq()).isEqualTo(2L);
        assertThat(result.firstBrokenId()).isEqualTo(2L);
        assertThat(result.actualHash()).isEqualTo(original.entryHash());
        assertThat(result.expectedHash()).isNotEqualTo(original.entryHash());
        assertThat(result.verifiedRecordCount()).isEqualTo(1);
        System.out.println("AUDIT_ARCHIVE_UNIT tamper seq=" + result.firstBrokenSeq()
                + " expected=" + result.expectedHash() + " actual=" + result.actualHash());
    }

    private Packed pack(LocalDate date, List<AuditArchiveEntry> entries, String previous) {
        byte[] gzip = AuditArchiveJsonl.gzip(entries);
        String sha256 = AuditArchiveJsonl.sha256(gzip);
        AuditArchiveManifest manifest = AuditArchiveManifestFactory.create(date, entries, previous, sha256);
        return new Packed(gzip, manifest);
    }

    private List<AuditArchiveEntry> chain(String prevHash, long startSeq, int count, String day) {
        List<AuditArchiveEntry> entries = new ArrayList<>();
        String previous = prevHash;
        for (int i = 0; i < count; i++) {
            long seq = startSeq + i;
            Instant occurredAt = Instant.parse(day + "T0" + (i + 1) + ":00:00Z");
            String detail = "row-" + seq;
            String entryHash = serializer.entryHash(new AuditChainRecord(
                    seq, occurredAt, null, "SITE_CREATED", "SITE", Long.toString(seq), detail, previous));
            entries.add(new AuditArchiveEntry(
                    seq, seq, occurredAt, null, "SITE_CREATED", "SITE", Long.toString(seq), 1L, detail, previous, entryHash));
            previous = entryHash;
        }
        return entries;
    }

    private record Packed(byte[] gzip, AuditArchiveManifest manifest) {
    }
}
