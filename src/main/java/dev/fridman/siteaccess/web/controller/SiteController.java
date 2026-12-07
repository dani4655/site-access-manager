package dev.fridman.siteaccess.web.controller;

import dev.fridman.siteaccess.service.SiteService;
import dev.fridman.siteaccess.web.dto.SiteDtos.CreateSiteRequest;
import dev.fridman.siteaccess.web.dto.SiteDtos.CreateZoneRequest;
import dev.fridman.siteaccess.web.dto.SiteDtos.SiteResponse;
import dev.fridman.siteaccess.web.dto.SiteDtos.ZoneResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.net.URI;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Sites")
@RestController
@RequestMapping("/api/v1/sites")
@RequiredArgsConstructor
public class SiteController {

    private final SiteService sites;

    @Operation(summary = "List sites")
    @GetMapping
    public List<SiteResponse> list() {
        return sites.list();
    }

    @Operation(summary = "Get a site")
    @GetMapping("/{id}")
    public SiteResponse get(@PathVariable Long id) {
        return sites.get(id);
    }

    @Operation(summary = "Create a site")
    @PreAuthorize("hasRole('ADMIN')")
    @PostMapping
    public ResponseEntity<SiteResponse> create(@Valid @RequestBody CreateSiteRequest request) {
        SiteResponse created = sites.create(request);
        return ResponseEntity.created(URI.create("/api/v1/sites/" + created.id())).body(created);
    }

    @Operation(summary = "List zones on a site")
    @GetMapping("/{siteId}/zones")
    public List<ZoneResponse> zones(@PathVariable Long siteId) {
        return sites.listZones(siteId);
    }

    @Operation(summary = "Add a zone to a site")
    @PreAuthorize("hasRole('ADMIN')")
    @PostMapping("/{siteId}/zones")
    public ResponseEntity<ZoneResponse> createZone(@PathVariable Long siteId, @Valid @RequestBody CreateZoneRequest request) {
        ZoneResponse created = sites.createZone(siteId, request);
        return ResponseEntity.created(URI.create("/api/v1/sites/" + siteId + "/zones")).body(created);
    }
}
