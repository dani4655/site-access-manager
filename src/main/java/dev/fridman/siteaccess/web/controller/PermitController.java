package dev.fridman.siteaccess.web.controller;

import dev.fridman.siteaccess.domain.PermitStatus;
import dev.fridman.siteaccess.service.PermitService;
import dev.fridman.siteaccess.web.dto.PageResponse;
import dev.fridman.siteaccess.web.dto.PermitDtos.ApprovePermitRequest;
import dev.fridman.siteaccess.web.dto.PermitDtos.CreatePermitRequest;
import dev.fridman.siteaccess.web.dto.PermitDtos.DecisionNoteRequest;
import dev.fridman.siteaccess.web.dto.PermitDtos.PermitResponse;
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
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Permits")
@RestController
@RequestMapping("/api/v1/permits")
@RequiredArgsConstructor
public class PermitController {

    private final PermitService permits;

    @Operation(summary = "Request an entry permit. Training is checked at approval, not at request time")
    @PreAuthorize("hasAnyRole('ADMIN','SECURITY_MANAGER','HOST_EMPLOYEE')")
    @PostMapping
    public ResponseEntity<PermitResponse> request(@Valid @RequestBody CreatePermitRequest request) {
        PermitResponse created = permits.request(request);
        return ResponseEntity.created(URI.create("/api/v1/permits/" + created.id())).body(created);
    }

    @Operation(summary = "List permits. Hosts only see permits they host")
    @GetMapping
    public PageResponse<PermitResponse> list(
            @RequestParam(required = false) PermitStatus status,
            @RequestParam(required = false) Long siteId,
            @RequestParam(required = false) Long subjectId,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return permits.list(status, siteId, subjectId, page, size);
    }

    @Operation(summary = "Approved permits that end within the given number of hours")
    @PreAuthorize("hasAnyRole('ADMIN','SECURITY_MANAGER','GUARD')")
    @GetMapping("/expiring")
    public List<PermitResponse> expiring(
            @RequestParam Long siteId,
            @RequestParam(defaultValue = "48") int withinHours) {
        return permits.expiring(siteId, withinHours);
    }

    @Operation(summary = "Look up a permit by its reference, for example PRM-2026-10001")
    @GetMapping("/by-reference/{reference}")
    public PermitResponse byReference(@PathVariable String reference) {
        return permits.getByReference(reference);
    }

    @Operation(summary = "Get a permit, including advisories that would block approval")
    @GetMapping("/{id:\\d+}")
    public PermitResponse get(@PathVariable Long id) {
        return permits.get(id);
    }

    @Operation(summary = "Approve a requested permit after training and watchlist checks")
    @PreAuthorize("hasAnyRole('ADMIN','SECURITY_MANAGER')")
    @PostMapping("/{id:\\d+}/approve")
    public PermitResponse approve(@PathVariable Long id, @Valid @RequestBody(required = false) ApprovePermitRequest request) {
        return permits.approve(id, request == null ? null : request.note());
    }

    @Operation(summary = "Reject a requested permit. A note is required")
    @PreAuthorize("hasAnyRole('ADMIN','SECURITY_MANAGER')")
    @PostMapping("/{id:\\d+}/reject")
    public PermitResponse reject(@PathVariable Long id, @Valid @RequestBody DecisionNoteRequest request) {
        return permits.reject(id, request.note());
    }

    @Operation(summary = "Revoke an approved permit. The person is not checked out automatically")
    @PreAuthorize("hasAnyRole('ADMIN','SECURITY_MANAGER')")
    @PostMapping("/{id:\\d+}/revoke")
    public PermitResponse revoke(@PathVariable Long id, @Valid @RequestBody DecisionNoteRequest request) {
        return permits.revoke(id, request.note());
    }
}
