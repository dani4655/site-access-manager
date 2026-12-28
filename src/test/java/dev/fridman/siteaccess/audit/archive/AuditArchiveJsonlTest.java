package dev.fridman.siteaccess.audit.archive;

import static org.assertj.core.api.Assertions.assertThat;

import dev.fridman.siteaccess.audit.AuditHasher;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

class AuditArchiveJsonlTest {

    @Test
    void gzipRoundTripPreservesRowsAndChecksumIsOverGzipBytes() {
        List<AuditArchiveEntry> entries = List.of(
                row(1, 1, "2026-12-20T08:00:00.123456Z", "first"),
                row(2, 2, "2026-12-20T09:00:00.000000Z", "second"));
        byte[] gzip = AuditArchiveJsonl.gzip(entries);

        assertThat(gzip).isNotEmpty();
        assertThat(AuditArchiveJsonl.sha256(gzip)).isEqualTo(AuditHasher.sha256Hex(gzip));
        assertThat(AuditArchiveJsonl.sha256(gzip)).isNotEqualTo(AuditHasher.sha256Hex("firstsecond"));

        List<AuditArchiveEntry> restored = AuditArchiveJsonl.readGzip(gzip);
        assertThat(restored).hasSize(2);
        assertThat(restored.get(0).seq()).isEqualTo(1);
        assertThat(restored.get(0).occurredAt()).isEqualTo(Instant.parse("2026-12-20T08:00:00.123456Z"));
        assertThat(restored.get(1).detail()).isEqualTo("second");
        assertThat(AuditArchiveJsonl.gzip(entries)).isEqualTo(gzip);
    }

    @Test
    void emptySegmentIsValidGzipWithStableChecksum() {
        byte[] gzip = AuditArchiveJsonl.gzip(List.of());
        assertThat(AuditArchiveJsonl.readGzip(gzip)).isEmpty();
        assertThat(AuditArchiveJsonl.sha256(gzip)).isEqualTo(AuditArchiveJsonl.sha256(AuditArchiveJsonl.gzip(List.of())));
    }

    private static AuditArchiveEntry row(long id, long seq, String occurredAt, String detail) {
        return new AuditArchiveEntry(
                id,
                seq,
                Instant.parse(occurredAt),
                7L,
                "GATE_CHECK_IN",
                "GATE_EVENT",
                "15",
                1L,
                detail,
                "prev",
                "hash");
    }
}
