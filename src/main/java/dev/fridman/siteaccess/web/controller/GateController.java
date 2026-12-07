package dev.fridman.siteaccess.web.controller;

import dev.fridman.siteaccess.service.GateService;
import dev.fridman.siteaccess.web.dto.GateDtos.CheckInRequest;
import dev.fridman.siteaccess.web.dto.GateDtos.CheckOutRequest;
import dev.fridman.siteaccess.web.dto.GateDtos.GateActivityReport;
import dev.fridman.siteaccess.web.dto.GateDtos.GateResult;
import dev.fridman.siteaccess.web.dto.GateDtos.OnSiteResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.time.LocalDate;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Gate")
@RestController
@RequiredArgsConstructor
@PreAuthorize("hasAnyRole('ADMIN','SECURITY_MANAGER','GUARD')")
public class GateController {

    private final GateService gate;

    @Operation(summary = "Admit a permit holder. A refusal is stored as a DENIED gate event and returned with outcome DENIED")
    @PostMapping("/api/v1/gates/check-in")
    public GateResult checkIn(@Valid @RequestBody CheckInRequest request) {
        return gate.checkIn(request);
    }

    @Operation(summary = "Record an exit. Allowed even when the permit has expired or been revoked")
    @PostMapping("/api/v1/gates/check-out")
    public GateResult checkOut(@Valid @RequestBody CheckOutRequest request) {
        return gate.checkOut(request);
    }

    @Operation(summary = "People whose latest movement at this site is a check-in")
    @GetMapping("/api/v1/sites/{siteId}/on-site")
    public List<OnSiteResponse> onSite(@PathVariable Long siteId) {
        return gate.onSite(siteId);
    }

    @Operation(summary = "Check-ins, check-outs, and denials for one site-local day. currentlyOnSite is the live headcount")
    @GetMapping("/api/v1/sites/{siteId}/gate-activity")
    public GateActivityReport activity(@PathVariable Long siteId, @RequestParam(required = false) LocalDate date) {
        return gate.dailyReport(siteId, date);
    }
}
