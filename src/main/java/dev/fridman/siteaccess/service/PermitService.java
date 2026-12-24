package dev.fridman.siteaccess.service;

import dev.fridman.siteaccess.config.PermitProperties;
import dev.fridman.siteaccess.domain.AuditActions;
import dev.fridman.siteaccess.domain.BusinessRuleException;
import dev.fridman.siteaccess.domain.NotFoundException;
import dev.fridman.siteaccess.domain.Permit;
import dev.fridman.siteaccess.domain.PermitStatus;
import dev.fridman.siteaccess.domain.PermitTransitions;
import dev.fridman.siteaccess.domain.Person;
import dev.fridman.siteaccess.domain.PersonType;
import dev.fridman.siteaccess.domain.Role;
import dev.fridman.siteaccess.domain.SafetyTraining;
import dev.fridman.siteaccess.domain.Site;
import dev.fridman.siteaccess.domain.UserAccount;
import dev.fridman.siteaccess.domain.WatchlistEntry;
import dev.fridman.siteaccess.domain.Zone;
import dev.fridman.siteaccess.domain.policy.AccessPolicy;
import dev.fridman.siteaccess.domain.policy.AccessPolicy.ApprovalAssessment;
import dev.fridman.siteaccess.domain.policy.AccessPolicy.ApprovalFacts;
import dev.fridman.siteaccess.domain.policy.AccessPolicy.TrainingFact;
import dev.fridman.siteaccess.domain.policy.AccessPolicy.WatchFact;
import dev.fridman.siteaccess.domain.policy.AccessPolicy.ZoneFact;
import dev.fridman.siteaccess.domain.policy.RuleViolation;
import dev.fridman.siteaccess.outbox.OutboxService;
import dev.fridman.siteaccess.outbox.SiteEventPayload;
import dev.fridman.siteaccess.repository.PermitRepository;
import dev.fridman.siteaccess.repository.SafetyTrainingRepository;
import dev.fridman.siteaccess.repository.WatchlistRepository;
import dev.fridman.siteaccess.repository.ZoneRepository;
import dev.fridman.siteaccess.security.CurrentUser;
import dev.fridman.siteaccess.web.ResponseMapper;
import dev.fridman.siteaccess.web.dto.PageResponse;
import dev.fridman.siteaccess.web.dto.PermitDtos.CreatePermitRequest;
import dev.fridman.siteaccess.web.dto.PermitDtos.PermitResponse;
import jakarta.persistence.criteria.Predicate;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.Year;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.BrokenBarrierException;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class PermitService {

    private static final int MAX_ZONES = 8;

    /**
     * Test seam. Production leaves this null. A test sets a barrier of two parties so both
     * approval transactions observe REQUESTED before either one writes.
     */
    public static volatile CyclicBarrier concurrentApprovalBarrier;

    private final PermitRepository permits;
    private final ZoneRepository zones;
    private final SafetyTrainingRepository trainings;
    private final WatchlistRepository watchlist;
    private final PersonService people;
    private final SiteService sites;
    private final CurrentUser currentUser;
    private final AuditService audit;
    private final ResponseMapper mapper;
    private final AccessPolicy policy;
    private final PermitProperties permitProperties;
    private final OutboxService outbox;
    private final Clock clock;

    @Transactional
    public PermitResponse request(CreatePermitRequest request) {
        UserAccount actor = currentUser.require();
        Site site = sites.load(request.siteId());
        Person subject = people.load(request.subjectId());
        Long hostId = resolveHostId(actor, request.hostId());
        Person host = people.load(hostId);
        validateParties(subject, host);
        validateWindow(request.validFrom(), request.validUntil());
        Set<Zone> selected = loadZones(site, request.zoneIds());

        Permit permit = new Permit();
        permit.setReference(nextReference());
        permit.setSite(site);
        permit.setSubject(subject);
        permit.setHost(host);
        permit.setPurpose(request.purpose().trim());
        permit.setStatus(PermitStatus.REQUESTED);
        permit.setValidFrom(request.validFrom());
        permit.setValidUntil(request.validUntil());
        permit.setRequestedBy(actor);
        permit.setZones(selected);
        permits.save(permit);
        audit.record(actor, AuditActions.PERMIT_REQUESTED, AuditActions.PERMIT, permit.getId().toString(), site,
                "subject=" + subject.getFullName());
        outbox.appendPermit(permit, SiteEventPayload.PERMIT_REQUESTED, null, clock.instant());
        return mapper.permit(permit, advisories(permit));
    }

    @Transactional(readOnly = true)
    public PermitResponse get(Long id) {
        Permit permit = loadDetailed(id);
        assertCanView(currentUser.require(), permit);
        return mapper.permit(permit, advisories(permit));
    }

    @Transactional(readOnly = true)
    public PermitResponse getByReference(String reference) {
        Permit permit = permits.findByReference(reference.trim())
                .orElseThrow(() -> new NotFoundException("Permit " + reference + " was not found"));
        assertCanView(currentUser.require(), permit);
        return mapper.permit(permit, advisories(permit));
    }

    @Transactional(readOnly = true)
    public PageResponse<PermitResponse> list(PermitStatus status, Long siteId, Long subjectId, int page, int size) {
        UserAccount actor = currentUser.require();
        Specification<Permit> spec = (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            if (status != null) {
                predicates.add(cb.equal(root.get("status"), status));
            }
            if (siteId != null) {
                predicates.add(cb.equal(root.get("site").get("id"), siteId));
            }
            if (subjectId != null) {
                predicates.add(cb.equal(root.get("subject").get("id"), subjectId));
            }
            if (actor.getRole() == Role.HOST_EMPLOYEE) {
                Long hostPersonId = actor.getPerson() == null ? -1L : actor.getPerson().getId();
                predicates.add(cb.equal(root.get("host").get("id"), hostPersonId));
            }
            if (predicates.isEmpty()) {
                return cb.conjunction();
            }
            return cb.and(predicates.toArray(Predicate[]::new));
        };
        return PageResponse.of(permits.findAll(spec, Pages.of(page, size, Sort.by(Sort.Direction.DESC, "createdAt")))
                .map(permit -> mapper.permit(permit, advisories(permit))));
    }

    @Transactional(readOnly = true)
    public List<PermitResponse> expiring(Long siteId, int withinHours) {
        currentUser.require();
        if (withinHours < 1 || withinHours > permitProperties.maxDurationDays() * 24) {
            throw new BusinessRuleException(
                    "WINDOW_INVALID",
                    "withinHours must be between 1 and " + (permitProperties.maxDurationDays() * 24));
        }
        sites.load(siteId);
        var now = clock.instant();
        List<Permit> due = permits.findExpiring(siteId, PermitStatus.APPROVED, now, now.plus(Duration.ofHours(withinHours)));
        if (due.isEmpty()) {
            return List.of();
        }
        List<Long> personIds = due.stream().map(permit -> permit.getSubject().getId()).distinct().toList();
        Map<Long, List<SafetyTraining>> trainingByPerson = new LinkedHashMap<>();
        for (SafetyTraining training : trainings.findByPersonIds(personIds)) {
            trainingByPerson.computeIfAbsent(training.getPerson().getId(), key -> new ArrayList<>()).add(training);
        }
        Map<Long, List<WatchlistEntry>> watchByPerson = new LinkedHashMap<>();
        for (WatchlistEntry entry : watchlist.findActiveForPeople(personIds, siteId)) {
            watchByPerson.computeIfAbsent(entry.getPerson().getId(), key -> new ArrayList<>()).add(entry);
        }
        return due.stream()
                .map(permit -> mapper.permit(permit, advisories(
                        permit,
                        trainingByPerson.getOrDefault(permit.getSubject().getId(), List.of()),
                        applicable(watchByPerson.getOrDefault(permit.getSubject().getId(), List.of()),
                                permit.getValidFrom(),
                                permit.getValidUntil()))))
                .toList();
    }

    @Transactional
    public PermitResponse approve(Long id, String note) {
        UserAccount actor = currentUser.require();
        Permit permit = loadDetailed(id);
        PermitTransitions.require(permit.getStatus(), PermitStatus.REQUESTED, "approve");
        awaitConcurrentApproval();
        if (!permit.getSubject().isActive()) {
            block(actor, permit, List.of(new RuleViolation("SUBJECT_INACTIVE", "Subject is inactive")));
        }
        ApprovalAssessment assessment = policy.assessApproval(facts(permit));
        if (!assessment.allowed()) {
            block(actor, permit, assessment.blockers());
        }
        permit.setStatus(PermitStatus.APPROVED);
        permit.setDecidedBy(actor);
        permit.setDecidedAt(clock.instant());
        permit.setDecisionNote(Texts.blankToNull(note));
        audit.record(actor, AuditActions.PERMIT_APPROVED, AuditActions.PERMIT, permit.getId().toString(), permit.getSite(),
                String.join("; ", assessment.warnings()));
        outbox.appendPermit(permit, SiteEventPayload.PERMIT_APPROVED, Texts.blankToNull(note), permit.getDecidedAt());
        return mapper.permit(permit, assessment.warnings());
    }

    @Transactional
    public PermitResponse reject(Long id, String note) {
        UserAccount actor = currentUser.require();
        Permit permit = loadDetailed(id);
        PermitTransitions.require(permit.getStatus(), PermitStatus.REQUESTED, "reject");
        permit.setStatus(PermitStatus.REJECTED);
        permit.setDecidedBy(actor);
        permit.setDecidedAt(clock.instant());
        permit.setDecisionNote(note.trim());
        audit.record(actor, AuditActions.PERMIT_REJECTED, AuditActions.PERMIT, permit.getId().toString(), permit.getSite(),
                note.trim());
        outbox.appendPermit(permit, SiteEventPayload.PERMIT_REJECTED, note.trim(), permit.getDecidedAt());
        return mapper.permit(permit, List.of());
    }

    @Transactional
    public PermitResponse revoke(Long id, String note) {
        UserAccount actor = currentUser.require();
        Permit permit = loadDetailed(id);
        PermitTransitions.require(permit.getStatus(), PermitStatus.APPROVED, "revoke");
        permit.setStatus(PermitStatus.REVOKED);
        permit.setDecidedBy(actor);
        permit.setDecidedAt(clock.instant());
        permit.setDecisionNote(note.trim());
        audit.record(actor, AuditActions.PERMIT_REVOKED, AuditActions.PERMIT, permit.getId().toString(), permit.getSite(),
                note.trim());
        outbox.appendPermit(permit, SiteEventPayload.PERMIT_REVOKED, note.trim(), permit.getDecidedAt());
        return mapper.permit(permit, List.of());
    }

    @Transactional
    public int expireDue() {
        Instant now = clock.instant();
        List<Long> dueIds = permits.lockDueForExpiry(PermitStatus.APPROVED.name(), now);
        int expired = 0;
        for (Long id : dueIds) {
            Permit permit = permits.findDetailedById(id).orElse(null);
            if (!stillDue(permit, now)) {
                continue;
            }
            permit.setStatus(PermitStatus.EXPIRED);
            audit.record(null, AuditActions.PERMIT_EXPIRED, AuditActions.PERMIT, permit.getId().toString(), permit.getSite(),
                    "validUntil=" + permit.getValidUntil());
            outbox.appendPermit(permit, SiteEventPayload.PERMIT_EXPIRED, "validUntil elapsed", now);
            expired++;
        }
        return expired;
    }

    private static boolean stillDue(Permit permit, Instant now) {
        return permit != null
                && permit.getStatus() == PermitStatus.APPROVED
                && permit.getValidUntil().isBefore(now);
    }

    private static void awaitConcurrentApproval() {
        CyclicBarrier barrier = concurrentApprovalBarrier;
        if (barrier == null) {
            return;
        }
        try {
            barrier.await(15, TimeUnit.SECONDS);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while waiting for the other approval", exception);
        } catch (BrokenBarrierException | TimeoutException exception) {
            throw new IllegalStateException("Concurrent approval barrier failed", exception);
        }
    }

    private void block(UserAccount actor, Permit permit, List<RuleViolation> blockers) {
        String codes = blockers.stream().map(RuleViolation::code).reduce((a, b) -> a + "," + b).orElse("");
        audit.recordCommitted(actor, AuditActions.APPROVAL_BLOCKED, AuditActions.PERMIT, permit.getId().toString(),
                permit.getSite(), codes);
        throw new BusinessRuleException(blockers);
    }

    private Long resolveHostId(UserAccount actor, Long requestedHostId) {
        if (actor.getRole() == Role.HOST_EMPLOYEE) {
            if (actor.getPerson() == null) {
                throw new BusinessRuleException("HOST_NOT_LINKED", "Host account is not linked to an employee record");
            }
            if (requestedHostId != null && !requestedHostId.equals(actor.getPerson().getId())) {
                throw new AccessDeniedException("Hosts can only request permits for themselves");
            }
            return actor.getPerson().getId();
        }
        if (requestedHostId == null) {
            throw new BusinessRuleException("HOST_REQUIRED", "hostId is required");
        }
        return requestedHostId;
    }

    private void validateParties(Person subject, Person host) {
        if (!subject.isActive() || !host.isActive()) {
            throw new BusinessRuleException("PERSON_INACTIVE", "Subject and host must be active");
        }
        if (subject.getPersonType() == PersonType.EMPLOYEE) {
            throw new BusinessRuleException(
                    "SUBJECT_IS_EMPLOYEE",
                    "Employees are admitted on staff credentials. Permits are for visitors and contractors");
        }
        if (host.getPersonType() != PersonType.EMPLOYEE) {
            throw new BusinessRuleException("HOST_NOT_EMPLOYEE", "The host must be an employee");
        }
        if (subject.getId().equals(host.getId())) {
            throw new BusinessRuleException("HOST_IS_SUBJECT", "The host and the subject must be different people");
        }
    }

    private void validateWindow(java.time.Instant validFrom, java.time.Instant validUntil) {
        var now = clock.instant();
        if (!validUntil.isAfter(validFrom)) {
            throw new BusinessRuleException("WINDOW_INVALID", "Permit end must be after its start");
        }
        if (!validUntil.isAfter(now)) {
            throw new BusinessRuleException("WINDOW_INVALID", "Permit end must be in the future");
        }
        if (validFrom.isBefore(now.minus(Duration.ofHours(12)))) {
            throw new BusinessRuleException("WINDOW_INVALID", "Permit start cannot be more than 12 hours in the past");
        }
        if (Duration.between(validFrom, validUntil).compareTo(Duration.ofDays(permitProperties.maxDurationDays())) > 0) {
            throw new BusinessRuleException(
                    "DURATION_EXCEEDED",
                    "A permit cannot be longer than " + permitProperties.maxDurationDays() + " days");
        }
    }

    private Set<Zone> loadZones(Site site, List<Long> zoneIds) {
        Set<Long> distinct = new LinkedHashSet<>(zoneIds);
        if (distinct.size() > MAX_ZONES) {
            throw new BusinessRuleException("TOO_MANY_ZONES", "A permit can cover at most " + MAX_ZONES + " zones");
        }
        List<Zone> found = zones.findBySite_IdAndIdIn(site.getId(), distinct);
        if (found.size() != distinct.size()) {
            throw new BusinessRuleException("ZONE_SITE_MISMATCH", "Every zone must belong to the permit site");
        }
        return new LinkedHashSet<>(found);
    }

    private String nextReference() {
        long sequence = permits.nextReferenceSequence().longValue();
        return "PRM-" + Year.now(clock).getValue() + "-" + String.format("%05d", sequence);
    }

    private Permit loadDetailed(Long id) {
        return permits.findDetailedById(id)
                .orElseThrow(() -> new NotFoundException("Permit " + id + " was not found"));
    }

    private void assertCanView(UserAccount actor, Permit permit) {
        if (actor.getRole() != Role.HOST_EMPLOYEE) {
            return;
        }
        Long hostId = actor.getPerson() == null ? null : actor.getPerson().getId();
        if (hostId == null || !hostId.equals(permit.getHost().getId())) {
            throw new AccessDeniedException("You can only view permits you host");
        }
    }

    private List<String> advisories(Permit permit) {
        if (permit.getStatus() != PermitStatus.REQUESTED && permit.getStatus() != PermitStatus.APPROVED) {
            return List.of();
        }
        return advisories(
                permit,
                trainings.findByPerson_IdOrderByValidUntilDesc(permit.getSubject().getId()),
                watchlist.findApplicable(
                        permit.getSubject().getId(), permit.getSite().getId(), permit.getValidFrom(), permit.getValidUntil()));
    }

    private List<String> advisories(Permit permit, List<SafetyTraining> trainingRows, List<WatchlistEntry> watchRows) {
        if (permit.getStatus() != PermitStatus.REQUESTED && permit.getStatus() != PermitStatus.APPROVED) {
            return List.of();
        }
        ApprovalAssessment assessment = policy.assessApproval(facts(permit, trainingRows, watchRows));
        List<String> notes = new ArrayList<>(assessment.warnings());
        if (permit.getStatus() == PermitStatus.APPROVED) {
            assessment.blockers().forEach(blocker ->
                    notes.add("No longer meets approval rules: " + blocker.message()));
        } else {
            assessment.blockers().forEach(blocker -> notes.add(blocker.code() + ": " + blocker.message()));
        }
        return List.copyOf(notes);
    }

    private static List<WatchlistEntry> applicable(List<WatchlistEntry> entries, Instant windowStart, Instant windowEnd) {
        return entries.stream()
                .filter(entry -> !entry.getActiveFrom().isAfter(windowEnd)
                        && (entry.getActiveUntil() == null || !entry.getActiveUntil().isBefore(windowStart)))
                .toList();
    }

    private ApprovalFacts facts(Permit permit) {
        return facts(
                permit,
                trainings.findByPerson_IdOrderByValidUntilDesc(permit.getSubject().getId()),
                watchlist.findApplicable(
                        permit.getSubject().getId(), permit.getSite().getId(), permit.getValidFrom(), permit.getValidUntil()));
    }

    private ApprovalFacts facts(Permit permit, List<SafetyTraining> trainingRows, List<WatchlistEntry> watchRows) {
        List<TrainingFact> trainingFacts = trainingRows.stream()
                .map(training -> new TrainingFact(training.getTrainingCode(), training.getValidUntil()))
                .toList();
        List<ZoneFact> zoneFacts = permit.getZones().stream()
                .map(zone -> new ZoneFact(zone.getId(), zone.getCode(), zone.getSensitivity(), zone.isEscortRequired()))
                .toList();
        List<WatchFact> watchFacts = watchRows.stream().map(this::watchFact).toList();
        return new ApprovalFacts(
                permit.getValidFrom(),
                permit.getValidUntil(),
                ZoneId.of(permit.getSite().getTimezone()),
                trainingFacts,
                zoneFacts,
                watchFacts);
    }

    private WatchFact watchFact(WatchlistEntry entry) {
        return new WatchFact(entry.getSeverity(), entry.getReason(), entry.getActiveFrom(), entry.getActiveUntil());
    }
}
