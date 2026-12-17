package dev.fridman.siteaccess.web.controller;

import dev.fridman.siteaccess.audit.AuditVerification;
import dev.fridman.siteaccess.audit.AuditVerificationService;
import dev.fridman.siteaccess.web.dto.AuditDtos.VerificationResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Audit")
@RestController
@RequiredArgsConstructor
public class AuditVerificationController {

    private final AuditVerificationService verification;

    @Operation(summary = "Recompute the audit hash chain and the signed checkpoints. ADMIN only.")
    @GetMapping({"/api/v1/audit/verify", "/api/audit/verify"})
    @PreAuthorize("hasRole('ADMIN')")
    public VerificationResponse verify() {
        AuditVerification result = verification.verify();
        return new VerificationResponse(
                result.status(), result.entriesChecked(), result.firstBrokenSeq(), result.reason());
    }
}
