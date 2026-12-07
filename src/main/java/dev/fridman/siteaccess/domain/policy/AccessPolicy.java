package dev.fridman.siteaccess.domain.policy;

import dev.fridman.siteaccess.domain.PermitStatus;
import dev.fridman.siteaccess.domain.TrainingCode;
import dev.fridman.siteaccess.domain.WatchSeverity;
import dev.fridman.siteaccess.domain.ZoneSensitivity;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * Pure entry rules used by approval and the gate.
 *
 * <p>Visitors and contractors need a site induction that covers the whole visit.
 * A restricted or critical zone also needs restricted-area training. A DENY hit
 * blocks the visit. A WATCH hit does not: the guard is told, and the decision is audited.
 * Training is judged on the site's local calendar date, because certificates expire on a date,
 * not at a timestamp.
 */
@Component
public class AccessPolicy {

    public ApprovalAssessment assessApproval(ApprovalFacts facts) {
        List<RuleViolation> blockers = new ArrayList<>();
        List<String> warnings = new ArrayList<>();

        if (!facts.validUntil().isAfter(facts.validFrom())) {
            blockers.add(new RuleViolation("WINDOW_INVALID", "Permit end must be after its start"));
        }

        LocalDate requiredThrough = facts.validUntil().atZone(facts.siteZone()).toLocalDate();
        if (!covers(facts.trainings(), TrainingCode.SITE_INDUCTION, requiredThrough)) {
            blockers.add(new RuleViolation(
                    "TRAINING_SITE_INDUCTION",
                    "SITE_INDUCTION must be valid through the permit end date (" + requiredThrough + ")"));
        }
        if (requiresRestrictedTraining(facts.zones())
                && !covers(facts.trainings(), TrainingCode.RESTRICTED_AREA, requiredThrough)) {
            blockers.add(new RuleViolation(
                    "TRAINING_RESTRICTED_AREA",
                    "RESTRICTED_AREA training must be valid through the permit end date ("
                            + requiredThrough + ") for restricted or critical zones"));
        }
        collectWatchSignals(facts.watchlist(), facts.validFrom(), facts.validUntil(), blockers, warnings);
        return new ApprovalAssessment(blockers.isEmpty(), List.copyOf(blockers), List.copyOf(warnings));
    }

    public CheckInAssessment assessCheckIn(CheckInFacts facts) {
        if (facts.permitStatus() != PermitStatus.APPROVED) {
            return deny("PERMIT_NOT_ACTIVE", "Permit is " + facts.permitStatus() + " and cannot be used for entry");
        }
        if (facts.now().isBefore(facts.validFrom()) || facts.now().isAfter(facts.validUntil())) {
            return deny("OUTSIDE_WINDOW", "Current time is outside the permit validity window");
        }
        if (facts.alreadyOnSite()) {
            return deny("ALREADY_ON_SITE", "Subject is already checked in at this site");
        }

        LocalDate today = facts.now().atZone(facts.siteZone()).toLocalDate();
        if (!covers(facts.trainings(), TrainingCode.SITE_INDUCTION, today)) {
            return deny("TRAINING_INVALID", "SITE_INDUCTION is missing or expired");
        }

        List<String> warnings = new ArrayList<>();
        if (facts.requestedZoneId() != null) {
            ZoneFact zone = facts.permitZones().stream()
                    .filter(candidate -> candidate.id() == facts.requestedZoneId())
                    .findFirst()
                    .orElse(null);
            if (zone == null) {
                return deny("ZONE_NOT_AUTHORIZED", "Permit does not authorize the requested zone");
            }
            if (zone.sensitivity().isRestricted()
                    && !covers(facts.trainings(), TrainingCode.RESTRICTED_AREA, today)) {
                return deny("TRAINING_INVALID", "RESTRICTED_AREA training is missing or expired");
            }
            if (zone.escortRequired()) {
                warnings.add("Escort required for zone " + zone.code());
            }
        }

        List<RuleViolation> blockers = new ArrayList<>();
        collectWatchSignals(facts.activeWatchlist(), facts.now(), facts.now(), blockers, warnings);
        if (!blockers.isEmpty()) {
            RuleViolation denyHit = blockers.getFirst();
            return deny(denyHit.code(), denyHit.message());
        }
        return new CheckInAssessment(true, null, "Entry allowed", List.copyOf(warnings));
    }

    private void collectWatchSignals(
            List<WatchFact> watches,
            Instant from,
            Instant until,
            List<RuleViolation> blockers,
            List<String> warnings) {
        for (WatchFact watch : watches) {
            if (!overlaps(watch, from, until)) {
                continue;
            }
            if (watch.severity() == WatchSeverity.DENY) {
                blockers.add(new RuleViolation("WATCHLIST_DENY", "Subject is on the DENY list: " + watch.reason()));
            } else {
                warnings.add("WATCH: " + watch.reason());
            }
        }
    }

    private boolean covers(List<TrainingFact> trainings, TrainingCode code, LocalDate through) {
        return trainings.stream()
                .filter(training -> training.code() == code)
                .anyMatch(training -> !training.validUntil().isBefore(through));
    }

    private boolean requiresRestrictedTraining(List<ZoneFact> zones) {
        return zones.stream().anyMatch(zone -> zone.sensitivity().isRestricted());
    }

    private boolean overlaps(WatchFact watch, Instant from, Instant until) {
        boolean startsBeforeEnd = !watch.activeFrom().isAfter(until);
        boolean endsAfterStart = watch.activeUntil() == null || !watch.activeUntil().isBefore(from);
        return startsBeforeEnd && endsAfterStart;
    }

    private static CheckInAssessment deny(String code, String message) {
        return new CheckInAssessment(false, code, message, List.of());
    }

    public record TrainingFact(TrainingCode code, LocalDate validUntil) {
    }

    public record ZoneFact(long id, String code, ZoneSensitivity sensitivity, boolean escortRequired) {
    }

    public record WatchFact(WatchSeverity severity, String reason, Instant activeFrom, Instant activeUntil) {
    }

    public record ApprovalFacts(
            Instant validFrom,
            Instant validUntil,
            ZoneId siteZone,
            List<TrainingFact> trainings,
            List<ZoneFact> zones,
            List<WatchFact> watchlist) {
    }

    public record ApprovalAssessment(boolean allowed, List<RuleViolation> blockers, List<String> warnings) {
    }

    public record CheckInFacts(
            PermitStatus permitStatus,
            Instant validFrom,
            Instant validUntil,
            Instant now,
            ZoneId siteZone,
            boolean alreadyOnSite,
            List<TrainingFact> trainings,
            List<ZoneFact> permitZones,
            Long requestedZoneId,
            List<WatchFact> activeWatchlist) {
    }

    public record CheckInAssessment(boolean allowed, String reasonCode, String message, List<String> warnings) {
    }
}
