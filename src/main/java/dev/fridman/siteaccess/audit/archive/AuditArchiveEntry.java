package dev.fridman.siteaccess.audit.archive;

import java.time.Instant;

/**
 * One audit-log row as it is written to a daily JSONL segment. Hash inputs match
 * {@code AuditChainRecord}; {@code id} and {@code siteId} are stored for the operator and are
 * not part of {@code entryHash}.
 */
public record AuditArchiveEntry(
        long id,
        long seq,
        Instant occurredAt,
        Long actorId,
        String action,
        String entityType,
        String entityId,
        Long siteId,
        String detail,
        String prevHash,
        String entryHash) {
}
