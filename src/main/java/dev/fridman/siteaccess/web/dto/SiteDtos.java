package dev.fridman.siteaccess.web.dto;

import dev.fridman.siteaccess.domain.ZoneSensitivity;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public final class SiteDtos {

    private SiteDtos() {
    }

    public record CreateSiteRequest(
            @NotBlank @Size(min = 2, max = 32) String code,
            @NotBlank @Size(max = 200) String name,
            @Size(max = 500) String address,
            @NotBlank @Size(max = 64) String timezone) {
    }

    public record SiteResponse(Long id, String code, String name, String address, String timezone) {
    }

    public record CreateZoneRequest(
            @NotBlank @Size(min = 2, max = 32) String code,
            @NotBlank @Size(max = 200) String name,
            @NotNull ZoneSensitivity sensitivity,
            boolean escortRequired) {
    }

    public record ZoneResponse(
            Long id,
            String code,
            String name,
            String sensitivity,
            boolean escortRequired) {
    }
}
