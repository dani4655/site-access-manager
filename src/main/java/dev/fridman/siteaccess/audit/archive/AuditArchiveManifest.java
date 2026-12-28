package dev.fridman.siteaccess.audit.archive;

import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import java.time.Instant;

@JsonPropertyOrder({
    "date",
    "fromTimestamp",
    "toTimestamp",
    "recordCount",
    "firstHash",
    "lastHash",
    "previousSegmentLastHash",
    "sha256"
})
public record AuditArchiveManifest(
        String date,
        Instant fromTimestamp,
        Instant toTimestamp,
        long recordCount,
        String firstHash,
        String lastHash,
        String previousSegmentLastHash,
        String sha256) {
}
