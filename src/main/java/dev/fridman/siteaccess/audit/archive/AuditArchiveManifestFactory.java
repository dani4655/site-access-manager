package dev.fridman.siteaccess.audit.archive;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;
import dev.fridman.siteaccess.audit.AuditCanonicalSerializer;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;

public final class AuditArchiveManifestFactory {

    private static final ObjectMapper JSON = AuditArchiveJson.MAPPER;

    private AuditArchiveManifestFactory() {
    }

    public static Instant startOfUtcDay(LocalDate date) {
        return date.atStartOfDay(ZoneOffset.UTC).toInstant();
    }

    public static Instant startOfNextUtcDay(LocalDate date) {
        return date.plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant();
    }

    public static AuditArchiveManifest create(
            LocalDate date,
            List<AuditArchiveEntry> entries,
            String previousSegmentLastHash,
            String sha256) {
        String previous = previousSegmentLastHash == null || previousSegmentLastHash.isBlank()
                ? AuditCanonicalSerializer.GENESIS_PREV_HASH
                : previousSegmentLastHash;
        String firstHash;
        String lastHash;
        if (entries.isEmpty()) {
            firstHash = previous;
            lastHash = previous;
        } else {
            firstHash = entries.get(0).entryHash();
            lastHash = entries.get(entries.size() - 1).entryHash();
        }
        return new AuditArchiveManifest(
                date.toString(),
                startOfUtcDay(date),
                startOfNextUtcDay(date),
                entries.size(),
                firstHash,
                lastHash,
                previous,
                sha256);
    }

    public static byte[] toJsonBytes(AuditArchiveManifest manifest) {
        try {
            return JSON.writeValueAsBytes(manifest);
        } catch (JacksonException exception) {
            throw new IllegalStateException("Could not serialize the audit archive manifest", exception);
        }
    }

    public static AuditArchiveManifest fromJsonBytes(byte[] json) {
        try {
            return JSON.readValue(json, AuditArchiveManifest.class);
        } catch (Exception exception) {
            throw new IllegalArgumentException("Audit archive manifest is not valid JSON", exception);
        }
    }

    public static boolean sameContent(AuditArchiveManifest left, AuditArchiveManifest right) {
        return left.date().equals(right.date())
                && left.fromTimestamp().equals(right.fromTimestamp())
                && left.toTimestamp().equals(right.toTimestamp())
                && left.recordCount() == right.recordCount()
                && left.firstHash().equals(right.firstHash())
                && left.lastHash().equals(right.lastHash())
                && left.previousSegmentLastHash().equals(right.previousSegmentLastHash())
                && left.sha256().equals(right.sha256());
    }
}
