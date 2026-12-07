package dev.fridman.siteaccess.web.controller;

import dev.fridman.siteaccess.service.WatchlistService;
import dev.fridman.siteaccess.web.dto.PageResponse;
import dev.fridman.siteaccess.web.dto.WatchlistDtos.CreateWatchlistRequest;
import dev.fridman.siteaccess.web.dto.WatchlistDtos.DeactivateWatchlistRequest;
import dev.fridman.siteaccess.web.dto.WatchlistDtos.WatchlistResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.net.URI;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Watchlist")
@RestController
@RequestMapping("/api/v1/watchlist")
@RequiredArgsConstructor
@PreAuthorize("hasAnyRole('ADMIN','SECURITY_MANAGER')")
public class WatchlistController {

    private final WatchlistService watchlist;

    @Operation(summary = "Add a WATCH or DENY entry. A null siteId applies to every site")
    @PostMapping
    public ResponseEntity<WatchlistResponse> add(@Valid @RequestBody CreateWatchlistRequest request) {
        WatchlistResponse created = watchlist.add(request);
        return ResponseEntity.created(URI.create("/api/v1/watchlist/" + created.id())).body(created);
    }

    @Operation(summary = "List watchlist entries. Filtering by site includes global entries")
    @GetMapping
    public PageResponse<WatchlistResponse> list(
            @RequestParam(required = false) Boolean active,
            @RequestParam(required = false) Long siteId,
            @RequestParam(required = false) Long personId,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return watchlist.list(active, siteId, personId, page, size);
    }

    @Operation(summary = "Deactivate an entry. The note is written to the audit log")
    @PostMapping("/{id}/deactivate")
    public WatchlistResponse deactivate(@PathVariable Long id, @Valid @RequestBody DeactivateWatchlistRequest request) {
        return watchlist.deactivate(id, request.note());
    }
}
