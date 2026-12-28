package dev.fridman.siteaccess.audit.archive;

import static org.assertj.core.api.Assertions.assertThat;

import dev.fridman.siteaccess.audit.AuditCanonicalSerializer;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

class AuditArchiveManifestFactoryTest {

    @Test
    void manifestRecordsUtcBoundsHashesAndGzipChecksum() {
        LocalDate date = LocalDate.parse("2026-12-20");
        AuditArchiveEntry first = entry(11, 4, "2026-12-20T01:00:00Z", "aa");
        AuditArchiveEntry last = entry(12, 5, "2026-12-20T02:00:00Z", "bb");
        byte[] gzip = AuditArchiveJsonl.gzip(List.of(first, last));
        String sha256 = AuditArchiveJsonl.sha256(gzip);

        AuditArchiveManifest manifest = AuditArchiveManifestFactory.create(
                date, List.of(first, last), "prev-hash", sha256);

        assertThat(manifest.date()).isEqualTo("2026-12-20");
        assertThat(manifest.fromTimestamp()).isEqualTo(Instant.parse("2026-12-20T00:00:00Z"));
        assertThat(manifest.toTimestamp()).isEqualTo(Instant.parse("2026-12-21T00:00:00Z"));
        assertThat(manifest.recordCount()).isEqualTo(2);
        assertThat(manifest.firstHash()).isEqualTo("aa");
        assertThat(manifest.lastHash()).isEqualTo("bb");
        assertThat(manifest.previousSegmentLastHash()).isEqualTo("prev-hash");
        assertThat(manifest.sha256()).isEqualTo(sha256);
        assertThat(sha256).hasSize(64);

        AuditArchiveManifest roundTrip = AuditArchiveManifestFactory.fromJsonBytes(
                AuditArchiveManifestFactory.toJsonBytes(manifest));
        assertThat(AuditArchiveManifestFactory.sameContent(manifest, roundTrip)).isTrue();
    }

    @Test
    void emptyDayKeepsThePreviousSegmentHash() {
        AuditArchiveManifest manifest = AuditArchiveManifestFactory.create(
                LocalDate.parse("2026-12-21"),
                List.of(),
                "last-of-previous",
                AuditArchiveJsonl.sha256(AuditArchiveJsonl.gzip(List.of())));
        assertThat(manifest.recordCount()).isZero();
        assertThat(manifest.firstHash()).isEqualTo("last-of-previous");
        assertThat(manifest.lastHash()).isEqualTo("last-of-previous");
        assertThat(manifest.previousSegmentLastHash()).isEqualTo("last-of-previous");
    }

    @Test
    void missingPreviousHashFallsBackToGenesis() {
        AuditArchiveManifest manifest = AuditArchiveManifestFactory.create(
                LocalDate.parse("2026-12-20"), List.of(), null, "abc");
        assertThat(manifest.previousSegmentLastHash()).isEqualTo(AuditCanonicalSerializer.GENESIS_PREV_HASH);
    }

    private static AuditArchiveEntry entry(long id, long seq, String occurredAt, String hash) {
        return new AuditArchiveEntry(
                id, seq, Instant.parse(occurredAt), null, "SITE_CREATED", "SITE", "1", 1L, "detail", "prev", hash);
    }
}
