package dev.fridman.siteaccess.web.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

public final class GateDtos {

    private GateDtos() {
    }

    public record CheckInRequest(
            @NotBlank @Size(max = 32) String permitReference,
            @NotBlank @Size(max = 80) String gateName,
            Long zoneId,
            @Size(max = 500) String note) {
    }

    public record CheckOutRequest(
            @NotNull Long personId,
            @NotNull Long siteId,
            @NotBlank @Size(max = 80) String gateName,
            @Size(max = 500) String note) {
    }

    public record GateEventResponse(
            Long id,
            Long siteId,
            Long personId,
            String personName,
            Long permitId,
            String permitReference,
            Long zoneId,
            String zoneCode,
            String eventType,
            String gateName,
            Instant occurredAt,
            String denialReason,
            String note) {
    }

    public record GateResult(
            String outcome,
            String reasonCode,
            String message,
            List<String> warnings,
            GateEventResponse event) {
    }

    public record OnSiteResponse(
            Long personId,
            String fullName,
            String personType,
            String company,
            Instant checkedInAt,
            String gateName,
            String currentZoneCode,
            String permitReference,
            String permitStatus,
            List<String> zoneCodes,
            String watchSeverity,
            String watchReason) {
    }

    public record GateBreakdown(String gateName, long checkIns, long checkOuts, long denials) {
    }

    public record ReasonCount(String reason, long count) {
    }

    public record GateActivityReport(
            Long siteId,
            LocalDate date,
            String timezone,
            long checkIns,
            long checkOuts,
            long denials,
            long currentlyOnSite,
            List<GateBreakdown> byGate,
            List<ReasonCount> denialReasons) {
    }
}
