package dev.fridman.siteaccess.service;

import dev.fridman.siteaccess.domain.AuditActions;
import dev.fridman.siteaccess.domain.BusinessRuleException;
import dev.fridman.siteaccess.domain.ConflictException;
import dev.fridman.siteaccess.domain.GateEvent;
import dev.fridman.siteaccess.domain.GateEventType;
import dev.fridman.siteaccess.domain.NotFoundException;
import dev.fridman.siteaccess.domain.Permit;
import dev.fridman.siteaccess.domain.PermitStatus;
import dev.fridman.siteaccess.domain.Person;
import dev.fridman.siteaccess.domain.Site;
import dev.fridman.siteaccess.domain.UserAccount;
import dev.fridman.siteaccess.domain.WatchSeverity;
import dev.fridman.siteaccess.domain.WatchlistEntry;
import dev.fridman.siteaccess.domain.Zone;
import dev.fridman.siteaccess.domain.policy.AccessPolicy;
import dev.fridman.siteaccess.domain.policy.AccessPolicy.CheckInAssessment;
import dev.fridman.siteaccess.domain.policy.AccessPolicy.CheckInFacts;
import dev.fridman.siteaccess.domain.policy.AccessPolicy.TrainingFact;
import dev.fridman.siteaccess.domain.policy.AccessPolicy.WatchFact;
import dev.fridman.siteaccess.domain.policy.AccessPolicy.ZoneFact;
import dev.fridman.siteaccess.repository.GateEventRepository;
import dev.fridman.siteaccess.repository.PermitRepository;
import dev.fridman.siteaccess.repository.PersonRepository;
import dev.fridman.siteaccess.repository.SafetyTrainingRepository;
import dev.fridman.siteaccess.outbox.OutboxService;
import dev.fridman.siteaccess.outbox.SiteEventPayload;
import dev.fridman.siteaccess.repository.WatchlistRepository;
import dev.fridman.siteaccess.security.CurrentUser;
import dev.fridman.siteaccess.web.ResponseMapper;
import dev.fridman.siteaccess.web.dto.GateDtos.CheckInRequest;
import dev.fridman.siteaccess.web.dto.GateDtos.CheckOutRequest;
import dev.fridman.siteaccess.web.dto.GateDtos.GateActivityReport;
import dev.fridman.siteaccess.web.dto.GateDtos.GateBreakdown;
import dev.fridman.siteaccess.web.dto.GateDtos.GateResult;
import dev.fridman.siteaccess.web.dto.GateDtos.OnSiteResponse;
import dev.fridman.siteaccess.web.dto.GateDtos.ReasonCount;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class GateService {

    private static final List<GateEventType> MOVEMENT = List.copyOf(EnumSet.of(GateEventType.CHECK_IN, GateEventType.CHECK_OUT));

    private final GateEventRepository events;
    private final PermitRepository permits;
    private final PersonRepository people;
    private final SafetyTrainingRepository trainings;
    private final WatchlistRepository watchlist;
    private final SiteService sites;
    private final CurrentUser currentUser;
    private final AuditService audit;
    private final AccessPolicy policy;
    private final ResponseMapper mapper;
    private final OutboxService outbox;
    private final Clock clock;

    @Transactional
    public GateResult checkIn(CheckInRequest request) {
        UserAccount guard = currentUser.require();
        Permit permit = permits.findByReference(request.permitReference().trim())
                .orElseThrow(() -> new NotFoundException("Permit " + request.permitReference() + " was not found"));
        Person subject = people.lockById(permit.getSubject().getId())
                .orElseThrow(() -> new NotFoundException("Person was not found"));
        if (!subject.isActive()) {
            return deny(guard, permit, null, request, "SUBJECT_INACTIVE", "Subject is inactive");
        }
        expireIfDue(permit);

        Zone zone = null;
        if (request.zoneId() != null) {
            zone = permit.getZones().stream()
                    .filter(candidate -> candidate.getId().equals(request.zoneId()))
                    .findFirst()
                    .orElse(null);
        }

        boolean onSite = isOnSite(permit.getSite().getId(), subject.getId());
        var now = clock.instant();
        List<TrainingFact> trainingFacts = trainings.findByPerson_IdOrderByValidUntilDesc(subject.getId()).stream()
                .map(training -> new TrainingFact(training.getTrainingCode(), training.getValidUntil()))
                .toList();
        List<WatchFact> watches = watchlist.findApplicable(subject.getId(), permit.getSite().getId(), now, now).stream()
                .map(entry -> new WatchFact(entry.getSeverity(), entry.getReason(), entry.getActiveFrom(), entry.getActiveUntil()))
                .toList();
        List<ZoneFact> zoneFacts = permit.getZones().stream()
                .map(item -> new ZoneFact(item.getId(), item.getCode(), item.getSensitivity(), item.isEscortRequired()))
                .toList();
        CheckInAssessment assessment = policy.assessCheckIn(new CheckInFacts(
                permit.getStatus(),
                permit.getValidFrom(),
                permit.getValidUntil(),
                now,
                ZoneId.of(permit.getSite().getTimezone()),
                onSite,
                trainingFacts,
                zoneFacts,
                request.zoneId(),
                watches));
        if (!assessment.allowed()) {
            return deny(guard, permit, zone, request, assessment.reasonCode(), assessment.message());
        }
        GateEvent event = record(guard, permit, zone, request.gateName(), request.note(), GateEventType.CHECK_IN, null);
        audit.record(guard, AuditActions.GATE_CHECK_IN, AuditActions.GATE_EVENT, event.getId().toString(), permit.getSite(),
                "gate=" + event.getGateName());
        return new GateResult("CHECKED_IN", null, assessment.message(), assessment.warnings(), mapper.gateEvent(event));
    }

    @Transactional
    public GateResult checkOut(CheckOutRequest request) {
        UserAccount guard = currentUser.require();
        Site site = sites.load(request.siteId());
        Person person = people.lockById(request.personId())
                .orElseThrow(() -> new NotFoundException("Person " + request.personId() + " was not found"));
        GateEvent open = events.findFirstBySite_IdAndPerson_IdAndEventTypeInOrderByOccurredAtDescIdDesc(
                        site.getId(), person.getId(), MOVEMENT)
                .filter(event -> event.getEventType() == GateEventType.CHECK_IN)
                .orElseThrow(() -> new ConflictException("Person is not currently on this site"));
        GateEvent event = new GateEvent();
        event.setSite(site);
        event.setPerson(person);
        event.setPermit(open.getPermit());
        event.setZone(open.getZone());
        event.setEventType(GateEventType.CHECK_OUT);
        event.setGateName(request.gateName().trim());
        event.setOccurredAt(clock.instant());
        event.setRecordedBy(guard);
        event.setNote(Texts.blankToNull(request.note()));
        events.save(event);
        outbox.appendGate(event);
        audit.record(guard, AuditActions.GATE_CHECK_OUT, AuditActions.GATE_EVENT, event.getId().toString(), site,
                "gate=" + event.getGateName());
        String message = "Exit recorded";
        if (open.getPermit() != null && open.getPermit().getStatus() != PermitStatus.APPROVED) {
            message = "Exit recorded. The permit is " + open.getPermit().getStatus() + "; the person was still inside";
        }
        return new GateResult("CHECKED_OUT", null, message, List.of(), mapper.gateEvent(event));
    }

    @Transactional(readOnly = true)
    public List<OnSiteResponse> onSite(Long siteId) {
        currentUser.require();
        Site site = sites.load(siteId);
        var now = clock.instant();
        List<OnSiteResponse> roster = new ArrayList<>();
        for (GateEvent event : events.findOpenVisits(siteId, MOVEMENT, GateEventType.CHECK_IN)) {
            List<WatchlistEntry> hits = watchlist.findApplicable(event.getPerson().getId(), siteId, now, now);
            WatchlistEntry flagged = hits.stream()
                    .filter(hit -> hit.getSeverity() == WatchSeverity.DENY)
                    .findFirst()
                    .orElse(hits.isEmpty() ? null : hits.getFirst());
            Permit permit = event.getPermit();
            List<String> zoneCodes = permit == null
                    ? List.of()
                    : permit.getZones().stream().map(Zone::getCode).sorted().toList();
            roster.add(new OnSiteResponse(
                    event.getPerson().getId(),
                    event.getPerson().getFullName(),
                    event.getPerson().getPersonType().name(),
                    event.getPerson().getCompany(),
                    event.getOccurredAt(),
                    event.getGateName(),
                    event.getZone() == null ? null : event.getZone().getCode(),
                    permit == null ? null : permit.getReference(),
                    permit == null ? null : permit.getStatus().name(),
                    zoneCodes,
                    flagged == null ? null : flagged.getSeverity().name(),
                    flagged == null ? null : flagged.getReason()));
        }
        roster.sort(Comparator.comparing(OnSiteResponse::checkedInAt));
        return roster;
    }

    @Transactional(readOnly = true)
    public GateActivityReport dailyReport(Long siteId, LocalDate date) {
        currentUser.require();
        Site site = sites.load(siteId);
        ZoneId zone = ZoneId.of(site.getTimezone());
        LocalDate reportDate = date == null ? LocalDate.now(clock.withZone(zone)) : date;
        ZonedDateTime start = reportDate.atStartOfDay(zone);
        List<GateEvent> day = events.findBySite_IdAndOccurredAtGreaterThanEqualAndOccurredAtLessThanOrderByOccurredAtAsc(
                siteId, start.toInstant(), start.plusDays(1).toInstant());

        long checkIns = 0;
        long checkOuts = 0;
        long denials = 0;
        Map<String, long[]> byGate = new TreeMap<>();
        Map<String, Long> reasons = new TreeMap<>();
        for (GateEvent event : day) {
            long[] counts = byGate.computeIfAbsent(event.getGateName(), key -> new long[3]);
            switch (event.getEventType()) {
                case CHECK_IN -> {
                    checkIns++;
                    counts[0]++;
                }
                case CHECK_OUT -> {
                    checkOuts++;
                    counts[1]++;
                }
                case DENIED -> {
                    denials++;
                    counts[2]++;
                    if (event.getDenialReason() != null) {
                        reasons.merge(event.getDenialReason(), 1L, Long::sum);
                    }
                }
            }
        }
        List<GateBreakdown> gates = byGate.entrySet().stream()
                .map(entry -> new GateBreakdown(entry.getKey(), entry.getValue()[0], entry.getValue()[1], entry.getValue()[2]))
                .toList();
        List<ReasonCount> denialReasons = reasons.entrySet().stream()
                .sorted(Map.Entry.<String, Long>comparingByValue().reversed())
                .map(entry -> new ReasonCount(entry.getKey(), entry.getValue()))
                .toList();
        return new GateActivityReport(
                siteId,
                reportDate,
                zone.getId(),
                checkIns,
                checkOuts,
                denials,
                events.findOpenVisits(siteId, MOVEMENT, GateEventType.CHECK_IN).size(),
                gates,
                denialReasons);
    }

    private GateResult deny(UserAccount guard, Permit permit, Zone zone, CheckInRequest request, String code, String message) {
        GateEvent event = record(guard, permit, zone, request.gateName(), message, GateEventType.DENIED, code);
        if (request.note() != null && !request.note().isBlank()) {
            String combined = message + " | " + request.note().trim();
            event.setNote(combined.length() > 500 ? combined.substring(0, 500) : combined);
        }
        audit.record(guard, AuditActions.GATE_DENIED, AuditActions.GATE_EVENT, event.getId().toString(), permit.getSite(), code);
        return new GateResult("DENIED", code, message, List.of(), mapper.gateEvent(event));
    }

    private GateEvent record(
            UserAccount guard,
            Permit permit,
            Zone zone,
            String gateName,
            String note,
            GateEventType type,
            String denialReason) {
        String gate = Texts.blankToNull(gateName);
        if (gate == null) {
            throw new BusinessRuleException("GATE_REQUIRED", "gateName is required");
        }
        GateEvent event = new GateEvent();
        event.setSite(permit.getSite());
        event.setPerson(permit.getSubject());
        event.setPermit(permit);
        event.setZone(zone);
        event.setEventType(type);
        event.setGateName(gate);
        event.setOccurredAt(clock.instant());
        event.setRecordedBy(guard);
        event.setNote(Texts.blankToNull(note));
        event.setDenialReason(denialReason);
        GateEvent saved = events.save(event);
        outbox.appendGate(saved);
        return saved;
    }

    private void expireIfDue(Permit permit) {
        if (permit.getStatus() == PermitStatus.APPROVED && permit.getValidUntil().isBefore(clock.instant())) {
            permit.setStatus(PermitStatus.EXPIRED);
            audit.record(null, AuditActions.PERMIT_EXPIRED, AuditActions.PERMIT, permit.getId().toString(), permit.getSite(),
                    "validUntil=" + permit.getValidUntil());
            outbox.appendPermit(permit, SiteEventPayload.PERMIT_EXPIRED, "validUntil elapsed", clock.instant());
        }
    }

    private boolean isOnSite(Long siteId, Long personId) {
        return events.findFirstBySite_IdAndPerson_IdAndEventTypeInOrderByOccurredAtDescIdDesc(siteId, personId, MOVEMENT)
                .filter(event -> event.getEventType() == GateEventType.CHECK_IN)
                .isPresent();
    }
}
