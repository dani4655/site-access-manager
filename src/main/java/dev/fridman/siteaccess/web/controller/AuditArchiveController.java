package dev.fridman.siteaccess.web.controller;

import dev.fridman.siteaccess.audit.archive.AuditArchiveVerification;
import dev.fridman.siteaccess.audit.archive.AuditArchiveVerificationService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Audit")
@RestController
@RequiredArgsConstructor
public class AuditArchiveController {

    private final AuditArchiveVerificationService verification;

    @Operation(summary = "Verify one archived UTC day's gzip JSONL, hash chain, and previous-segment continuity. ADMIN only.")
    @PostMapping("/api/admin/audit-archive/{date}/verify")
    @PreAuthorize("hasRole('ADMIN')")
    public AuditArchiveVerification verify(@PathVariable String date) {
        return verification.verifyAsAdmin(date);
    }
}
