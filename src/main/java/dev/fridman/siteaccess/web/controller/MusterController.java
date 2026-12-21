package dev.fridman.siteaccess.web.controller;

import dev.fridman.siteaccess.service.MusterService;
import dev.fridman.siteaccess.service.MusterSseHub;
import dev.fridman.siteaccess.web.dto.MusterDtos.CheckOffRequest;
import dev.fridman.siteaccess.web.dto.MusterDtos.CheckOffResponse;
import dev.fridman.siteaccess.web.dto.MusterDtos.CloseMusterResponse;
import dev.fridman.siteaccess.web.dto.MusterDtos.MusterResponse;
import dev.fridman.siteaccess.web.dto.MusterDtos.TriggerMusterRequest;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.net.URI;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@Tag(name = "Musters")
@RestController
@RequestMapping("/api/v1/sites/{siteId}/musters")
@RequiredArgsConstructor
public class MusterController {

    private final MusterService musters;
    private final MusterSseHub streams;

    @Operation(summary = "Trigger an emergency muster and snapshot everyone currently on site")
    @PreAuthorize("hasAnyRole('ADMIN','SECURITY_MANAGER')")
    @PostMapping
    public ResponseEntity<MusterResponse> trigger(
            @PathVariable Long siteId, @Valid @RequestBody TriggerMusterRequest request) {
        MusterResponse created = musters.trigger(siteId, request);
        return ResponseEntity.created(URI.create("/api/v1/sites/" + siteId + "/musters/" + created.id())).body(created);
    }

    @Operation(summary = "Muster summary and roll, filterable by status and zone")
    @PreAuthorize("hasAnyRole('ADMIN','SECURITY_MANAGER','GUARD')")
    @GetMapping("/{musterId}")
    public MusterResponse get(
            @PathVariable Long siteId,
            @PathVariable Long musterId,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String zone) {
        return musters.get(siteId, musterId, status, zone);
    }

    @Operation(summary = "Mark a person accounted for or in need of assistance at a muster point")
    @PreAuthorize("hasAnyRole('ADMIN','SECURITY_MANAGER','GUARD')")
    @PostMapping("/{musterId}/check-off")
    public CheckOffResponse checkOff(
            @PathVariable Long siteId,
            @PathVariable Long musterId,
            @Valid @RequestBody CheckOffRequest request) {
        return musters.checkOff(siteId, musterId, request);
    }

    @Operation(summary = "Close an active muster and return the compliance summary")
    @PreAuthorize("hasAnyRole('ADMIN','SECURITY_MANAGER')")
    @PostMapping("/{musterId}/close")
    public CloseMusterResponse close(@PathVariable Long siteId, @PathVariable Long musterId) {
        return musters.close(siteId, musterId);
    }

    @Operation(summary = "Server-sent events for a muster: snapshot, roll updates, and closure")
    @PreAuthorize("hasAnyRole('ADMIN','SECURITY_MANAGER','GUARD')")
    @GetMapping(path = "/{musterId}/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter stream(@PathVariable Long siteId, @PathVariable Long musterId) {
        musters.requireVisible(siteId, musterId);
        return streams.subscribe(musterId, () -> musters.snapshotForStream(siteId, musterId));
    }
}
