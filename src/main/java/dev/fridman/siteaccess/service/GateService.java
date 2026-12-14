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
import dev.fridman.siteaccess.service.GateReadQueries.GateCount;
import dev.fridman.siteaccess.service.GateReadQueries.OpenVisit;
import dev.fridman.siteaccess.service.GateReadQueries.WatchHit;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class GateService {

    private static final List<GateEventType> MOVEMENT = List.copyOf(EnumSet.of(GateEventType.CHECK_IN, GateEventType.CHECK_OUT));

    private final GateEventRepository events;
    private final GateReadQueries reads;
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

        boolean onSite = events.findLatestMovementType(permit.getSite().getId(), subject.getId()).stream()
                .findFirst()
                .filter("CHECK_IN"::equals)
                .isPresent();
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
        sites.load(siteId);
        List<OpenVisit> visits = reads.openVisits(siteId);
        if (visits.isEmpty()) {
            return List.of();
        }
        var now = clock.instant();
        List<Long> personIds = visits.stream().map(OpenVisit::personId).toList();
        List<Long> permitIds = visits.stream().map(OpenVisit::permitId).filter(Objects::nonNull).distinct().toList();
        Map<Long, WatchHit> watches = reads.watchFlags(siteId, personIds, now);
        Map<Long, List<String>> zones = reads.zoneCodes(permitIds);
        List<OnSiteResponse> roster = new ArrayList<>(visits.size());
        for (OpenVisit visit : visits) {
            WatchHit watch = watches.get(visit.personId());
            List<String> zoneCodes = visit.permitId() == null
                    ? List.of()
                    : zones.getOrDefault(visit.permitId(), List.of());
            roster.add(new OnSiteResponse(
                    visit.personId(),
                    visit.fullName(),
                    visit.personType(),
                    visit.company(),
                    visit.checkedInAt(),
                    visit.gateName(),
                    visit.zoneCode(),
                    visit.permitReference(),
                    visit.permitStatus(),
                    zoneCodes,
                    watch == null ? null : watch.severity(),
                    watch == null ? null : watch.reason()));
        }
        return roster;
    }

    @Transactional(readOnly = true)
    public GateActivityReport dailyReport(Long siteId, LocalDate date) {
        currentUser.require();
        Site site = sites.load(siteId);
        ZoneId zone = ZoneId.of(site.getTimezone());
        LocalDate reportDate = date == null ? LocalDate.now(clock.withZone(zone)) : date;
        ZonedDateTime start = reportDate.atStartOfDay(zone);
        var from = start.toInstant();
        var to = start.plusDays(1).toInstant();

        long checkIns = 0;
        long checkOuts = 0;
        long denials = 0;
        Map<String, long[]> byGate = new TreeMap<>();
        for (GateCount row : reads.dailyCounts(siteId, from, to)) {
            long[] counts = byGate.computeIfAbsent(row.gateName(), key -> new long[3]);
            switch (row.eventType()) {
                case "CHECK_IN" -> {
                    checkIns += row.count();
                    counts[0] += row.count();
                }
                case "CHECK_OUT" -> {
                    checkOuts += row.count();
                    counts[1] += row.count();
                }
                case "DENIED" -> {
                    denials += row.count();
                    counts[2] += row.count();
                }
                default -> {
                    // event_type is constrained to the three values above
                }
            }
        }
        List<GateBreakdown> gates = byGate.entrySet().stream()
                .map(entry -> new GateBreakdown(entry.getKey(), entry.getValue()[0], entry.getValue()[1], entry.getValue()[2]))
                .toList();
        List<ReasonCount> denialReasons = reads.denialReasons(siteId, from, to).stream()
                .map(row -> new ReasonCount(row.reason(), row.count()))
                .toList();
        return new GateActivityReport(
                siteId,
                reportDate,
                zone.getId(),
                checkIns,
                checkOuts,
                denials,
                reads.openVisitCount(siteId),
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

}
