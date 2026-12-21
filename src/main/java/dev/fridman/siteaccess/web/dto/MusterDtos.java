package dev.fridman.siteaccess.web.dto;

import dev.fridman.siteaccess.domain.MusterRollStatus;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;

public final class MusterDtos {

    private MusterDtos() {
    }

    public record TriggerMusterRequest(
            @NotBlank @Size(max = 500) String reason) {
    }

    public record CheckOffRequest(
            @NotNull Long personId,
            @NotNull MusterRollStatus status,
            @NotBlank @Size(max = 120) String musterPoint,
            @Size(max = 500) String notes) {
    }

    public record ZoneCount(
            String zoneCode,
            long total,
            long accounted,
            long missing,
            long assistanceNeeded) {
    }

    public record RollEntryResponse(
            Long id,
            Long personId,
            String fullName,
            String personType,
            Long zoneId,
            String zoneCode,
            Instant checkedInAt,
            String status,
            String musterPoint,
            Long accountedById,
            String accountedBy,
            Instant accountedAt,
            String notes,
            boolean lateDiscovered,
            long version) {
    }

    public record MusterSummary(
            long total,
            long accounted,
            long missing,
            long assistanceNeeded,
            List<ZoneCount> byZone) {
    }

    public record MusterResponse(
            Long id,
            Long siteId,
            String reason,
            String status,
            Long triggeredById,
            Instant triggeredAt,
            Long closedById,
            Instant closedAt,
            int totalHeadcount,
            long version,
            MusterSummary summary,
            List<RollEntryResponse> entries) {
    }

    public record CheckOffResponse(
            RollEntryResponse entry,
            MusterSummary summary,
            boolean replayed) {
    }

    public record UnaccountedPerson(
            Long personId,
            String fullName,
            String zoneCode,
            Instant checkedInAt) {
    }

    public record CloseMusterResponse(
            Long id,
            Long siteId,
            String status,
            Instant triggeredAt,
            Instant closedAt,
            long durationSeconds,
            int totalHeadcount,
            long accountedCount,
            long assistanceNeededCount,
            long assistanceEvents,
            long unaccountedCount,
            List<UnaccountedPerson> unaccountedPeople) {
    }

    public record MusterClosedEvent(
            Long musterId,
            Long siteId,
            String status,
            Instant closedAt,
            CloseMusterResponse compliance) {
    }
}
