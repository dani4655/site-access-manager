package dev.fridman.siteaccess.web.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;

public final class PermitDtos {

    private PermitDtos() {
    }

    public record PersonSummary(Long id, String fullName, String personType, String company) {
    }

    public record ZoneSummary(Long id, String code, String name, String sensitivity, boolean escortRequired) {
    }

    public record CreatePermitRequest(
            @NotNull Long siteId,
            @NotNull Long subjectId,
            Long hostId,
            @NotBlank @Size(max = 500) String purpose,
            @NotNull Instant validFrom,
            @NotNull Instant validUntil,
            @NotEmpty List<Long> zoneIds) {
    }

    public record ApprovePermitRequest(@Size(max = 500) String note) {
    }

    public record DecisionNoteRequest(@NotBlank @Size(max = 500) String note) {
    }

    public record PermitResponse(
            Long id,
            String reference,
            Long siteId,
            String siteCode,
            PersonSummary subject,
            PersonSummary host,
            String purpose,
            String status,
            Instant validFrom,
            Instant validUntil,
            List<ZoneSummary> zones,
            String requestedBy,
            Instant requestedAt,
            String decidedBy,
            Instant decidedAt,
            String decisionNote,
            List<String> advisories) {
    }
}
