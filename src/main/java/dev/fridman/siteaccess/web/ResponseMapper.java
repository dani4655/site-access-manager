package dev.fridman.siteaccess.web;

import dev.fridman.siteaccess.domain.AuditLog;
import dev.fridman.siteaccess.domain.GateEvent;
import dev.fridman.siteaccess.domain.Permit;
import dev.fridman.siteaccess.domain.Person;
import dev.fridman.siteaccess.domain.SafetyTraining;
import dev.fridman.siteaccess.domain.Site;
import dev.fridman.siteaccess.domain.UserAccount;
import dev.fridman.siteaccess.domain.WatchlistEntry;
import dev.fridman.siteaccess.domain.Zone;
import dev.fridman.siteaccess.web.dto.AuditDtos.AuditResponse;
import dev.fridman.siteaccess.web.dto.GateDtos.GateEventResponse;
import dev.fridman.siteaccess.web.dto.PermitDtos.PermitResponse;
import dev.fridman.siteaccess.web.dto.PermitDtos.PersonSummary;
import dev.fridman.siteaccess.web.dto.PermitDtos.ZoneSummary;
import dev.fridman.siteaccess.web.dto.PersonDtos.PersonResponse;
import dev.fridman.siteaccess.web.dto.PersonDtos.TrainingResponse;
import dev.fridman.siteaccess.web.dto.SiteDtos.SiteResponse;
import dev.fridman.siteaccess.web.dto.SiteDtos.ZoneResponse;
import dev.fridman.siteaccess.web.dto.UserDtos.UserResponse;
import dev.fridman.siteaccess.web.dto.WatchlistDtos.WatchlistResponse;
import java.util.Comparator;
import java.util.List;
import org.springframework.stereotype.Component;

@Component
public class ResponseMapper {

    public SiteResponse site(Site site) {
        return new SiteResponse(site.getId(), site.getCode(), site.getName(), site.getAddress(), site.getTimezone());
    }

    public ZoneResponse zone(Zone zone) {
        return new ZoneResponse(
                zone.getId(),
                zone.getCode(),
                zone.getName(),
                zone.getSensitivity().name(),
                zone.isEscortRequired());
    }

    public PersonResponse person(Person person) {
        return new PersonResponse(
                person.getId(),
                person.getPersonType().name(),
                person.getFullName(),
                person.getEmail(),
                person.getPhone(),
                person.getCompany(),
                person.getDocumentId(),
                person.getEmployeeNumber(),
                person.getDepartment(),
                person.getJobTitle(),
                person.isActive(),
                person.getCreatedAt());
    }

    public TrainingResponse training(SafetyTraining training) {
        return new TrainingResponse(
                training.getId(),
                training.getTrainingCode().name(),
                training.getCompletedOn(),
                training.getValidUntil(),
                training.getCertificateRef());
    }

    public PersonSummary personSummary(Person person) {
        return new PersonSummary(
                person.getId(),
                person.getFullName(),
                person.getPersonType().name(),
                person.getCompany());
    }

    public PermitResponse permit(Permit permit, List<String> advisories) {
        List<ZoneSummary> zones = permit.getZones().stream()
                .map(zone -> new ZoneSummary(
                        zone.getId(),
                        zone.getCode(),
                        zone.getName(),
                        zone.getSensitivity().name(),
                        zone.isEscortRequired()))
                .sorted(Comparator.comparing(ZoneSummary::code))
                .toList();
        return new PermitResponse(
                permit.getId(),
                permit.getReference(),
                permit.getSite().getId(),
                permit.getSite().getCode(),
                personSummary(permit.getSubject()),
                personSummary(permit.getHost()),
                permit.getPurpose(),
                permit.getStatus().name(),
                permit.getValidFrom(),
                permit.getValidUntil(),
                zones,
                permit.getRequestedBy().getUsername(),
                permit.getCreatedAt(),
                permit.getDecidedBy() == null ? null : permit.getDecidedBy().getUsername(),
                permit.getDecidedAt(),
                permit.getDecisionNote(),
                advisories);
    }

    public GateEventResponse gateEvent(GateEvent event) {
        return new GateEventResponse(
                event.getId(),
                event.getSite().getId(),
                event.getPerson().getId(),
                event.getPerson().getFullName(),
                event.getPermit() == null ? null : event.getPermit().getId(),
                event.getPermit() == null ? null : event.getPermit().getReference(),
                event.getZone() == null ? null : event.getZone().getId(),
                event.getZone() == null ? null : event.getZone().getCode(),
                event.getEventType().name(),
                event.getGateName(),
                event.getOccurredAt(),
                event.getDenialReason(),
                event.getNote());
    }

    public WatchlistResponse watchlist(WatchlistEntry entry) {
        return new WatchlistResponse(
                entry.getId(),
                entry.getPerson().getId(),
                entry.getPerson().getFullName(),
                entry.getSite() == null ? null : entry.getSite().getId(),
                entry.getSeverity().name(),
                entry.getReason(),
                entry.getActiveFrom(),
                entry.getActiveUntil(),
                entry.isActive(),
                entry.getCreatedAt());
    }

    public AuditResponse audit(AuditLog log) {
        return new AuditResponse(
                log.getId(),
                log.getOccurredAt(),
                log.getActor() == null ? null : log.getActor().getUsername(),
                log.getAction(),
                log.getEntityType(),
                log.getEntityId(),
                log.getSite() == null ? null : log.getSite().getId(),
                log.getDetail());
    }

    public UserResponse user(UserAccount account) {
        Person person = account.getPerson();
        return new UserResponse(
                account.getId(),
                account.getUsername(),
                account.getRole().name(),
                person == null ? null : person.getId(),
                person == null ? null : person.getFullName(),
                account.isEnabled());
    }
}
