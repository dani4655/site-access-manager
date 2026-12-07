package dev.fridman.siteaccess.domain.policy;

import static org.assertj.core.api.Assertions.assertThat;

import dev.fridman.siteaccess.domain.PermitStatus;
import dev.fridman.siteaccess.domain.TrainingCode;
import dev.fridman.siteaccess.domain.WatchSeverity;
import dev.fridman.siteaccess.domain.ZoneSensitivity;
import dev.fridman.siteaccess.domain.policy.AccessPolicy.ApprovalFacts;
import dev.fridman.siteaccess.domain.policy.AccessPolicy.CheckInFacts;
import dev.fridman.siteaccess.domain.policy.AccessPolicy.TrainingFact;
import dev.fridman.siteaccess.domain.policy.AccessPolicy.WatchFact;
import dev.fridman.siteaccess.domain.policy.AccessPolicy.ZoneFact;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;

class AccessPolicyTest {

    private final AccessPolicy policy = new AccessPolicy();
    private final ZoneId jerusalem = ZoneId.of("Asia/Jerusalem");

    @Test
    void approvesVisitorWhenInductionCoversTheLocalEndDate() {
        var assessment = policy.assessApproval(approval(
                endOfDay(2026, 12, 7),
                List.of(training(TrainingCode.SITE_INDUCTION, LocalDate.of(2026, 12, 7))),
                List.of(zone(1, "PRODUCTION", ZoneSensitivity.CONTROLLED, false)),
                List.of()));

        assertThat(assessment.allowed()).isTrue();
        assertThat(assessment.blockers()).isEmpty();
    }

    @Test
    void blocksInductionThatExpiresTheDayBeforeTheVisitEnds() {
        var assessment = policy.assessApproval(approval(
                endOfDay(2026, 12, 8),
                List.of(training(TrainingCode.SITE_INDUCTION, LocalDate.of(2026, 12, 7))),
                List.of(zone(1, "PRODUCTION", ZoneSensitivity.CONTROLLED, false)),
                List.of()));

        assertThat(assessment.allowed()).isFalse();
        assertThat(assessment.blockers()).extracting(RuleViolation::code).contains("TRAINING_SITE_INDUCTION");
    }

    @Test
    void blocksRestrictedZoneWithoutRestrictedAreaTraining() {
        var assessment = policy.assessApproval(approval(
                endOfDay(2026, 12, 7),
                List.of(training(TrainingCode.SITE_INDUCTION, LocalDate.of(2026, 12, 31))),
                List.of(zone(3, "CLEANROOM", ZoneSensitivity.CRITICAL, true)),
                List.of()));

        assertThat(assessment.allowed()).isFalse();
        assertThat(assessment.blockers()).extracting(RuleViolation::code).containsExactly("TRAINING_RESTRICTED_AREA");
    }

    @Test
    void denyListBlocksAndWatchListOnlyWarns() {
        Instant from = Instant.parse("2026-12-07T06:00:00Z");
        Instant until = Instant.parse("2026-12-07T16:00:00Z");
        var denied = policy.assessApproval(approval(until, covered(), controlled(), List.of(
                new WatchFact(WatchSeverity.DENY, "badge mismatch", from.minusSeconds(3600), null))));
        assertThat(denied.allowed()).isFalse();
        assertThat(denied.blockers()).extracting(RuleViolation::code).contains("WATCHLIST_DENY");

        var watched = policy.assessApproval(approval(until, covered(), controlled(), List.of(
                new WatchFact(WatchSeverity.WATCH, "tailgating review", from.minusSeconds(3600), null))));
        assertThat(watched.allowed()).isTrue();
        assertThat(watched.warnings()).anyMatch(warning -> warning.contains("tailgating review"));
    }

    @Test
    void ignoreWatchlistThatDoesNotOverlapTheVisit() {
        Instant from = Instant.parse("2026-12-07T06:00:00Z");
        Instant until = Instant.parse("2026-12-07T16:00:00Z");
        var assessment = policy.assessApproval(approval(until, covered(), controlled(), List.of(
                new WatchFact(WatchSeverity.DENY, "old incident", from.minusSeconds(86_400), from.minusSeconds(60)))));

        assertThat(assessment.allowed()).isTrue();
        assertThat(assessment.warnings()).isEmpty();
    }

    @Test
    void checkInAllowsAValidPermitAndWarnsWhenTheZoneNeedsAnEscort() {
        Instant now = Instant.parse("2026-12-07T09:00:00Z");
        var assessment = policy.assessCheckIn(checkIn(
                PermitStatus.APPROVED,
                now.minusSeconds(60),
                now.plusSeconds(3600),
                now,
                false,
                covered(),
                List.of(zone(3, "CLEANROOM", ZoneSensitivity.RESTRICTED, true)),
                3L,
                List.of(new WatchFact(WatchSeverity.WATCH, "extra scrutiny", now.minusSeconds(10), null))));

        assertThat(assessment.allowed()).isTrue();
        assertThat(assessment.warnings()).anyMatch(warning -> warning.contains("Escort required"));
        assertThat(assessment.warnings()).anyMatch(warning -> warning.contains("extra scrutiny"));
    }

    @Test
    void checkInDeniesClosedPermitsWrongZonesAndRepeatEntry() {
        Instant now = Instant.parse("2026-12-07T09:00:00Z");
        assertThat(policy.assessCheckIn(checkIn(
                PermitStatus.REQUESTED, now.minusSeconds(60), now.plusSeconds(60), now, false, covered(), controlled(), null, List.of()))
                .reasonCode()).isEqualTo("PERMIT_NOT_ACTIVE");
        assertThat(policy.assessCheckIn(checkIn(
                PermitStatus.APPROVED, now.plusSeconds(60), now.plusSeconds(3600), now, false, covered(), controlled(), null, List.of()))
                .reasonCode()).isEqualTo("OUTSIDE_WINDOW");
        assertThat(policy.assessCheckIn(checkIn(
                PermitStatus.APPROVED, now.minusSeconds(60), now.plusSeconds(60), now, true, covered(), controlled(), null, List.of()))
                .reasonCode()).isEqualTo("ALREADY_ON_SITE");
        assertThat(policy.assessCheckIn(checkIn(
                PermitStatus.APPROVED, now.minusSeconds(60), now.plusSeconds(60), now, false, covered(), controlled(), 99L, List.of()))
                .reasonCode()).isEqualTo("ZONE_NOT_AUTHORIZED");
        assertThat(policy.assessCheckIn(checkIn(
                PermitStatus.APPROVED, now.minusSeconds(60), now.plusSeconds(60), now, false,
                List.of(training(TrainingCode.SITE_INDUCTION, LocalDate.of(2026, 12, 6))),
                controlled(), null, List.of()))
                .reasonCode()).isEqualTo("TRAINING_INVALID");
    }

    @Test
    void perimeterEntryDoesNotRequireRestrictedTraining() {
        Instant now = Instant.parse("2026-12-07T09:00:00Z");
        var assessment = policy.assessCheckIn(checkIn(
                PermitStatus.APPROVED,
                now.minusSeconds(60),
                now.plusSeconds(3600),
                now,
                false,
                List.of(training(TrainingCode.SITE_INDUCTION, LocalDate.of(2026, 12, 7))),
                List.of(zone(3, "CLEANROOM", ZoneSensitivity.CRITICAL, true)),
                null,
                List.of()));

        assertThat(assessment.allowed()).isTrue();
    }

    @Test
    void activeDenyBlocksCheckIn() {
        Instant now = Instant.parse("2026-12-07T09:00:00Z");
        var assessment = policy.assessCheckIn(checkIn(
                PermitStatus.APPROVED,
                now.minusSeconds(60),
                now.plusSeconds(3600),
                now,
                false,
                covered(),
                controlled(),
                null,
                List.of(new WatchFact(WatchSeverity.DENY, "do not admit", now.minusSeconds(10), null))));

        assertThat(assessment.allowed()).isFalse();
        assertThat(assessment.reasonCode()).isEqualTo("WATCHLIST_DENY");
    }

    private ApprovalFacts approval(Instant until, List<TrainingFact> trainings, List<ZoneFact> zones, List<WatchFact> watches) {
        Instant from = until.minusSeconds(8 * 3600);
        return new ApprovalFacts(from, until, jerusalem, trainings, zones, watches);
    }

    private Instant endOfDay(int year, int month, int day) {
        return ZonedDateTime.of(year, month, day, 23, 30, 0, 0, jerusalem).toInstant();
    }

    private List<TrainingFact> covered() {
        return List.of(
                training(TrainingCode.SITE_INDUCTION, LocalDate.of(2026, 12, 31)),
                training(TrainingCode.RESTRICTED_AREA, LocalDate.of(2026, 12, 31)));
    }

    private TrainingFact training(TrainingCode code, LocalDate validUntil) {
        return new TrainingFact(code, validUntil);
    }

    private List<ZoneFact> controlled() {
        return List.of(zone(2, "PRODUCTION", ZoneSensitivity.CONTROLLED, false));
    }

    private ZoneFact zone(long id, String code, ZoneSensitivity sensitivity, boolean escort) {
        return new ZoneFact(id, code, sensitivity, escort);
    }

    private CheckInFacts checkIn(
            PermitStatus status,
            Instant from,
            Instant until,
            Instant now,
            boolean alreadyOnSite,
            List<TrainingFact> trainings,
            List<ZoneFact> zones,
            Long zoneId,
            List<WatchFact> watches) {
        return new CheckInFacts(status, from, until, now, jerusalem, alreadyOnSite, trainings, zones, zoneId, watches);
    }
}
