package dev.fridman.siteaccess.audit;

import java.time.Instant;

/**
 * The fields that go into one audit-chain hash. {@code actorId} is the stored
 * {@code audit_log.actor_id}, not a live username, so a later rename does not rewrite history.
 */
public record AuditChainRecord(
        long seq,
        Instant occurredAt,
        Long actorId,
        String action,
        String entityType,
        String entityId,
        String detail,
        String prevHash) {
}
