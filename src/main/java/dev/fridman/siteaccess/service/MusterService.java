package dev.fridman.siteaccess.service;

import dev.fridman.siteaccess.domain.AuditActions;
import dev.fridman.siteaccess.domain.BusinessRuleException;
import dev.fridman.siteaccess.domain.ConflictException;
import dev.fridman.siteaccess.domain.MusterEvent;
import dev.fridman.siteaccess.domain.MusterRollEntry;
import dev.fridman.siteaccess.domain.MusterRollStatus;
import dev.fridman.siteaccess.domain.MusterStatus;
import dev.fridman.siteaccess.domain.NotFoundException;
import dev.fridman.siteaccess.domain.Person;
import dev.fridman.siteaccess.domain.Site;
import dev.fridman.siteaccess.domain.UserAccount;
import dev.fridman.siteaccess.domain.Zone;
import dev.fridman.siteaccess.outbox.MusterEventPayload;
import dev.fridman.siteaccess.outbox.OutboxService;
import dev.fridman.siteaccess.repository.MusterEventRepository;
import dev.fridman.siteaccess.repository.MusterRollEntryRepository;
import dev.fridman.siteaccess.repository.PersonRepository;
import dev.fridman.siteaccess.repository.ZoneRepository;
import dev.fridman.siteaccess.security.CurrentUser;
import dev.fridman.siteaccess.service.MusterReadQueries.OnSitePerson;
import dev.fridman.siteaccess.service.MusterReadQueries.RollCounts;
import dev.fridman.siteaccess.service.MusterReadQueries.RollRow;
import dev.fridman.siteaccess.web.dto.MusterDtos.CheckOffRequest;
import dev.fridman.siteaccess.web.dto.MusterDtos.CheckOffResponse;
import dev.fridman.siteaccess.web.dto.MusterDtos.CloseMusterResponse;
import dev.fridman.siteaccess.web.dto.MusterDtos.MusterClosedEvent;
import dev.fridman.siteaccess.web.dto.MusterDtos.MusterResponse;
import dev.fridman.siteaccess.web.dto.MusterDtos.MusterSummary;
import dev.fridman.siteaccess.web.dto.MusterDtos.RollEntryResponse;
import dev.fridman.siteaccess.web.dto.MusterDtos.TriggerMusterRequest;
import dev.fridman.siteaccess.web.dto.MusterDtos.UnaccountedPerson;
import dev.fridman.siteaccess.web.dto.MusterDtos.ZoneCount;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.CannotSerializeTransactionException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
@RequiredArgsConstructor
public class MusterService {

    private final MusterEventRepository musters;
    private final MusterRollEntryRepository rolls;
    private final MusterReadQueries reads;
    private final MusterSiteLock siteLock;
    private final PersonRepository people;
    private final ZoneRepository zones;
    private final SiteService sites;
    private final CurrentUser currentUser;
    private final AuditService audit;
    private final OutboxService outbox;
    private final MusterSseHub sse;
    private final MusterAfterCommit afterCommit;
    private final Clock clock;
    private final PlatformTransactionManager transactionManager;

    /**
     * Creates an ACTIVE muster and snapshots everyone whose latest movement is a check-in.
     *
     * <p>The transaction is {@code REPEATABLE READ}. PostgreSQL takes that snapshot at the first
     * statement, which is the site advisory lock. Every later read in this transaction, including
     * the roster query, sees the gate log as of that instant. A check-in or check-out that commits
     * afterwards is outside the snapshot: a new arrival is not on the roll until a guard checks
     * them off as late-discovered, and a person who leaves after the snapshot remains on the roll
     * because they were on site when the alarm started. {@code DENIED} never changes presence.
     *
     * <p>READ COMMITTED would re-read committed gate writes between statements, so the snapshot
     * could mix people who were on site at different moments. Gate check-in already locks the
     * person row; locking every person before knowing the on-site set is not possible, and locking
     * the whole {@code gate_event} table would stall every site. REPEATABLE READ keeps the gate
     * available and still freezes one consistent roster.
     *
     * <p>Two concurrent triggers for the same site serialize on the advisory lock. Under
     * REPEATABLE READ the waiter may not see the winner's ACTIVE row. PostgreSQL then raises a
     * serialization failure or the partial unique index rejects the insert. The trigger retries
     * once in a new transaction; the second attempt sees the ACTIVE row and returns HTTP 409.
     */
    public MusterResponse trigger(Long siteId, TriggerMusterRequest request) {
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        tx.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        try {
            return tx.execute(status -> triggerInTransaction(siteId, request));
        } catch (CannotAcquireLockException | CannotSerializeTransactionException | DataIntegrityViolationException conflict) {
            try {
                return tx.execute(status -> triggerInTransaction(siteId, request));
            } catch (CannotAcquireLockException | CannotSerializeTransactionException | DataIntegrityViolationException retry) {
                throw new ConflictException("An active muster already exists for this site");
            }
        }
    }

    private MusterResponse triggerInTransaction(Long siteId, TriggerMusterRequest request) {
        UserAccount actor = currentUser.require();
        Site site = sites.load(siteId);
        siteLock.lockSite(siteId);
        // REPEATABLE READ snapshot is already frozen. Re-check after the lock so a waiter
        // that started after the winner committed still sees the ACTIVE row when the
        // isolation level allows it. The partial unique index covers the REPEATABLE READ case.
        if (musters.existsBySite_IdAndStatus(siteId, MusterStatus.ACTIVE)) {
            throw new ConflictException("An active muster already exists for this site");
        }
        String reason = request.reason().trim();
        Instant triggeredAt = clock.instant();
        Long musterId = reads.insertActive(siteId, reason, actor.getId(), triggeredAt);
        if (musterId == null) {
            throw new ConflictException("An active muster already exists for this site");
        }
        MusterEvent muster = musters.findById(musterId)
                .orElseThrow(() -> new NotFoundException("Muster " + musterId + " was not found"));
        List<OnSitePerson> snapshot = reads.snapshotOnSite(siteId);
        reads.insertSnapshot(muster.getId(), snapshot);
        muster.setTotalHeadcount(snapshot.size());
        musters.saveAndFlush(muster);
        audit.record(actor, AuditActions.MUSTER_TRIGGERED, AuditActions.MUSTER, muster.getId().toString(), site,
                "reason=" + reason + " headcount=" + snapshot.size());
        outbox.appendMuster(new MusterEventPayload(
                MusterEventPayload.SCHEMA_VERSION,
                UUID.randomUUID(),
                MusterEventPayload.TRIGGERED,
                muster.getTriggeredAt(),
                site.getId(),
                site.getCode(),
                muster.getId(),
                null,
                "active",
                reason,
                null,
                snapshot.size()));
        return view(muster, null, null);
    }

    @Transactional(readOnly = true)
    public MusterResponse get(Long siteId, Long musterId, String status, String zone) {
        currentUser.require();
        MusterEvent muster = load(siteId, musterId);
        return view(muster, parseStatus(status), Texts.blankToNull(zone) == null ? null : zone.trim().toUpperCase());
    }

    @Transactional(readOnly = true)
    public MusterResponse snapshotForStream(Long siteId, Long musterId) {
        currentUser.require();
        return view(load(siteId, musterId), null, null);
    }

    @Transactional(readOnly = true)
    public void requireVisible(Long siteId, Long musterId) {
        currentUser.require();
        load(siteId, musterId);
    }

    @Transactional
    public CheckOffResponse checkOff(Long siteId, Long musterId, CheckOffRequest request) {
        UserAccount actor = currentUser.require();
        if (request.status() != MusterRollStatus.ACCOUNTED_FOR && request.status() != MusterRollStatus.ASSISTANCE_NEEDED) {
            throw new BusinessRuleException("MUSTER_STATUS_INVALID", "Check-off status must be ACCOUNTED_FOR or ASSISTANCE_NEEDED");
        }
        String musterPoint = request.musterPoint().trim();
        String notes = Texts.blankToNull(request.notes());
        MusterEvent muster = musters.lockById(musterId)
                .orElseThrow(() -> new NotFoundException("Muster " + musterId + " was not found"));
        if (!muster.getSite().getId().equals(siteId)) {
            throw new NotFoundException("Muster " + musterId + " was not found");
        }
        if (muster.getStatus() != MusterStatus.ACTIVE) {
            throw new ConflictException("Muster is closed");
        }
        Person person = people.findById(request.personId())
                .orElseThrow(() -> new NotFoundException("Person " + request.personId() + " was not found"));
        MusterRollEntry entry = rolls.lockByMusterAndPerson(musterId, person.getId()).orElse(null);
        boolean late = false;
        if (entry == null) {
            entry = lateDiscovery(muster, person);
            late = true;
        } else if (sameCheckOff(entry, request.status(), musterPoint, notes)) {
            return new CheckOffResponse(toEntry(reads.roll(musterId, null, null).stream()
                    .filter(row -> row.personId() == person.getId())
                    .findFirst()
                    .orElseThrow()), summary(musterId), true);
        }
        entry.setStatus(request.status());
        entry.setMusterPoint(musterPoint);
        entry.setAccountedBy(actor);
        entry.setAccountedAt(clock.instant());
        entry.setNotes(notes);
        rolls.saveAndFlush(entry);
        if (late) {
            muster.setTotalHeadcount(muster.getTotalHeadcount() + 1);
            musters.saveAndFlush(muster);
        }
        String detail = "person=" + person.getId()
                + " status=" + request.status().name()
                + " point=" + musterPoint
                + (late ? " late=true" : "");
        audit.record(actor, AuditActions.MUSTER_CHECK_OFF, AuditActions.MUSTER, muster.getId().toString(), muster.getSite(), detail);
        outbox.appendMuster(new MusterEventPayload(
                MusterEventPayload.SCHEMA_VERSION,
                UUID.randomUUID(),
                MusterEventPayload.CHECK_OFF,
                entry.getAccountedAt(),
                muster.getSite().getId(),
                muster.getSite().getCode(),
                muster.getId(),
                Long.toString(person.getId()),
                request.status().name().toLowerCase(),
                notes,
                musterPoint,
                muster.getTotalHeadcount()));
        RollEntryResponse updated = toEntry(reads.roll(musterId, null, null).stream()
                .filter(row -> row.personId() == person.getId())
                .findFirst()
                .orElseThrow());
        MusterSummary summary = summary(musterId);
        afterCommit.run(() -> sse.rollUpdate(musterId, updated));
        return new CheckOffResponse(updated, summary, false);
    }

    @Transactional
    public CloseMusterResponse close(Long siteId, Long musterId) {
        UserAccount actor = currentUser.require();
        MusterEvent muster = musters.lockById(musterId)
                .orElseThrow(() -> new NotFoundException("Muster " + musterId + " was not found"));
        if (!muster.getSite().getId().equals(siteId)) {
            throw new NotFoundException("Muster " + musterId + " was not found");
        }
        if (muster.getStatus() != MusterStatus.ACTIVE) {
            throw new ConflictException("Muster is already closed");
        }
        muster.setStatus(MusterStatus.CLOSED);
        muster.setClosedBy(actor);
        muster.setClosedAt(clock.instant());
        musters.saveAndFlush(muster);
        CloseMusterResponse compliance = compliance(muster);
        audit.record(actor, AuditActions.MUSTER_CLOSED, AuditActions.MUSTER, muster.getId().toString(), muster.getSite(),
                "durationSeconds=" + compliance.durationSeconds()
                        + " accounted=" + compliance.accountedCount()
                        + " unaccounted=" + compliance.unaccountedCount());
        outbox.appendMuster(new MusterEventPayload(
                MusterEventPayload.SCHEMA_VERSION,
                UUID.randomUUID(),
                MusterEventPayload.CLOSED,
                muster.getClosedAt(),
                muster.getSite().getId(),
                muster.getSite().getCode(),
                muster.getId(),
                null,
                "closed",
                muster.getReason(),
                null,
                muster.getTotalHeadcount()));
        MusterClosedEvent closed = new MusterClosedEvent(
                muster.getId(), muster.getSite().getId(), muster.getStatus().name(), muster.getClosedAt(), compliance);
        afterCommit.run(() -> sse.musterClosed(musterId, closed));
        return compliance;
    }

    private MusterRollEntry lateDiscovery(MusterEvent muster, Person person) {
        OnSitePerson visit = reads.currentVisit(muster.getSite().getId(), person.getId());
        MusterRollEntry entry = new MusterRollEntry();
        entry.setMuster(muster);
        entry.setPerson(person);
        entry.setLateDiscovered(true);
        entry.setStatus(MusterRollStatus.MISSING);
        if (visit != null) {
            entry.setCheckedInAt(visit.checkedInAt());
            if (visit.zoneId() != null) {
                Zone zone = zones.findById(visit.zoneId()).orElse(null);
                entry.setLastKnownZone(zone);
            }
        }
        try {
            return rolls.saveAndFlush(entry);
        } catch (DataIntegrityViolationException exception) {
            return rolls.lockByMusterAndPerson(muster.getId(), person.getId())
                    .orElseThrow(() -> exception);
        }
    }

    private static boolean sameCheckOff(MusterRollEntry entry, MusterRollStatus status, String musterPoint, String notes) {
        return entry.getStatus() == status
                && Objects.equals(entry.getMusterPoint(), musterPoint)
                && Objects.equals(Texts.blankToNull(entry.getNotes()), notes);
    }

    private MusterEvent load(Long siteId, Long musterId) {
        sites.load(siteId);
        return musters.findByIdAndSite_Id(musterId, siteId)
                .orElseThrow(() -> new NotFoundException("Muster " + musterId + " was not found"));
    }

    private MusterResponse view(MusterEvent muster, MusterRollStatus status, String zone) {
        List<RollEntryResponse> entries = reads.roll(muster.getId(), status, zone).stream()
                .map(this::toEntry)
                .toList();
        return new MusterResponse(
                muster.getId(),
                muster.getSite().getId(),
                muster.getReason(),
                muster.getStatus().name(),
                muster.getTriggeredBy().getId(),
                muster.getTriggeredAt(),
                muster.getClosedBy() == null ? null : muster.getClosedBy().getId(),
                muster.getClosedAt(),
                muster.getTotalHeadcount(),
                muster.getVersion() == null ? 0L : muster.getVersion(),
                summary(muster.getId()),
                entries);
    }

    private MusterSummary summary(long musterId) {
        RollCounts counts = reads.counts(musterId);
        List<ZoneCount> byZone = reads.byZone(musterId).stream()
                .map(row -> new ZoneCount(row.zoneCode(), row.total(), row.accounted(), row.missing(), row.assistanceNeeded()))
                .toList();
        return new MusterSummary(counts.total(), counts.accounted(), counts.missing(), counts.assistanceNeeded(), byZone);
    }

    private CloseMusterResponse compliance(MusterEvent muster) {
        RollCounts counts = reads.counts(muster.getId());
        List<UnaccountedPerson> unaccounted = reads.roll(muster.getId(), MusterRollStatus.MISSING, null).stream()
                .map(row -> new UnaccountedPerson(row.personId(), row.fullName(), row.zoneCode(), row.checkedInAt()))
                .toList();
        long duration = Duration.between(muster.getTriggeredAt(), muster.getClosedAt()).toSeconds();
        return new CloseMusterResponse(
                muster.getId(),
                muster.getSite().getId(),
                muster.getStatus().name(),
                muster.getTriggeredAt(),
                muster.getClosedAt(),
                duration,
                muster.getTotalHeadcount(),
                counts.accounted(),
                counts.assistanceNeeded(),
                reads.assistanceEvents(muster.getId()),
                counts.missing(),
                unaccounted);
    }

    private RollEntryResponse toEntry(RollRow row) {
        return new RollEntryResponse(
                row.id(),
                row.personId(),
                row.fullName(),
                row.personType(),
                row.zoneId(),
                row.zoneCode(),
                row.checkedInAt(),
                row.status(),
                row.musterPoint(),
                row.accountedById(),
                row.accountedBy(),
                row.accountedAt(),
                row.notes(),
                row.lateDiscovered(),
                row.version());
    }

    private static MusterRollStatus parseStatus(String status) {
        String value = Texts.blankToNull(status);
        if (value == null) {
            return null;
        }
        try {
            return MusterRollStatus.valueOf(value.trim().toUpperCase());
        } catch (IllegalArgumentException exception) {
            throw new BusinessRuleException("MUSTER_STATUS_INVALID", "Unknown roll status: " + status);
        }
    }
}
