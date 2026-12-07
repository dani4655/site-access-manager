package dev.fridman.siteaccess.web.controller;

import dev.fridman.siteaccess.service.AuditQueryService;
import dev.fridman.siteaccess.web.dto.AuditDtos.AuditResponse;
import dev.fridman.siteaccess.web.dto.PageResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Audit")
@RestController
@RequestMapping("/api/v1/audit")
@RequiredArgsConstructor
@PreAuthorize("hasAnyRole('ADMIN','SECURITY_MANAGER')")
public class AuditController {

    private final AuditQueryService audit;

    @Operation(summary = "Decision log for permits, gate events, watchlist changes, and master data")
    @GetMapping
    public PageResponse<AuditResponse> search(
            @RequestParam(required = false) String entityType,
            @RequestParam(required = false) String entityId,
            @RequestParam(required = false) Long siteId,
            @RequestParam(required = false) String action,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return audit.search(entityType, entityId, siteId, action, page, size);
    }
}
