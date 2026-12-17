package dev.fridman.siteaccess.web.dto;

import java.time.Instant;

public final class AuditDtos {

    private AuditDtos() {
    }

    public record AuditResponse(
            Long id,
            Instant occurredAt,
            String actorUsername,
            String action,
            String entityType,
            String entityId,
            Long siteId,
            String detail) {
    }

    public record VerificationResponse(
            String status,
            long entriesChecked,
            Long firstBrokenSeq,
            String reason) {
    }
}
