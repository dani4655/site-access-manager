package dev.fridman.siteaccess.web.dto;

import dev.fridman.siteaccess.domain.WatchSeverity;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;

public final class WatchlistDtos {

    private WatchlistDtos() {
    }

    public record CreateWatchlistRequest(
            @NotNull Long personId,
            Long siteId,
            @NotNull WatchSeverity severity,
            @NotBlank @Size(max = 500) String reason,
            @NotNull Instant activeFrom,
            Instant activeUntil) {
    }

    public record DeactivateWatchlistRequest(@NotBlank @Size(max = 500) String note) {
    }

    public record WatchlistResponse(
            Long id,
            Long personId,
            String personName,
            Long siteId,
            String severity,
            String reason,
            Instant activeFrom,
            Instant activeUntil,
            boolean active,
            Instant createdAt) {
    }
}
