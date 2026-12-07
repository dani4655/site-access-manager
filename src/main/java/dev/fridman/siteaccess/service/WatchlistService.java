package dev.fridman.siteaccess.service;

import dev.fridman.siteaccess.domain.AuditActions;
import dev.fridman.siteaccess.domain.BusinessRuleException;
import dev.fridman.siteaccess.domain.ConflictException;
import dev.fridman.siteaccess.domain.NotFoundException;
import dev.fridman.siteaccess.domain.Person;
import dev.fridman.siteaccess.domain.Site;
import dev.fridman.siteaccess.domain.UserAccount;
import dev.fridman.siteaccess.domain.WatchlistEntry;
import dev.fridman.siteaccess.repository.WatchlistRepository;
import dev.fridman.siteaccess.security.CurrentUser;
import dev.fridman.siteaccess.web.ResponseMapper;
import dev.fridman.siteaccess.web.dto.PageResponse;
import dev.fridman.siteaccess.web.dto.WatchlistDtos.CreateWatchlistRequest;
import dev.fridman.siteaccess.web.dto.WatchlistDtos.WatchlistResponse;
import jakarta.persistence.criteria.Predicate;
import java.util.ArrayList;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class WatchlistService {

    private final WatchlistRepository entries;
    private final PersonService people;
    private final SiteService sites;
    private final CurrentUser currentUser;
    private final AuditService audit;
    private final ResponseMapper mapper;

    @Transactional
    public WatchlistResponse add(CreateWatchlistRequest request) {
        UserAccount actor = currentUser.require();
        if (request.activeUntil() != null && !request.activeUntil().isAfter(request.activeFrom())) {
            throw new BusinessRuleException("WINDOW_INVALID", "activeUntil must be after activeFrom");
        }
        Person person = people.load(request.personId());
        Site site = request.siteId() == null ? null : sites.load(request.siteId());
        WatchlistEntry entry = new WatchlistEntry();
        entry.setPerson(person);
        entry.setSite(site);
        entry.setSeverity(request.severity());
        entry.setReason(request.reason().trim());
        entry.setActiveFrom(request.activeFrom());
        entry.setActiveUntil(request.activeUntil());
        entry.setActive(true);
        entry.setCreatedBy(actor);
        entries.save(entry);
        audit.record(actor, AuditActions.WATCHLIST_ADDED, AuditActions.WATCHLIST, entry.getId().toString(), site,
                request.severity() + " " + person.getFullName());
        return mapper.watchlist(entry);
    }

    @Transactional(readOnly = true)
    public PageResponse<WatchlistResponse> list(Boolean active, Long siteId, Long personId, int page, int size) {
        currentUser.require();
        Specification<WatchlistEntry> spec = (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            if (active != null) {
                predicates.add(cb.equal(root.get("active"), active));
            }
            if (personId != null) {
                predicates.add(cb.equal(root.get("person").get("id"), personId));
            }
            if (siteId != null) {
                predicates.add(cb.or(
                        cb.isNull(root.get("site")),
                        cb.equal(root.get("site").get("id"), siteId)));
            }
            if (predicates.isEmpty()) {
                return cb.conjunction();
            }
            return cb.and(predicates.toArray(Predicate[]::new));
        };
        return PageResponse.of(entries.findAll(spec, Pages.of(page, size, Sort.by(Sort.Direction.DESC, "createdAt")))
                .map(mapper::watchlist));
    }

    @Transactional
    public WatchlistResponse deactivate(Long id, String note) {
        UserAccount actor = currentUser.require();
        WatchlistEntry entry = entries.findById(id)
                .orElseThrow(() -> new NotFoundException("Watchlist entry " + id + " was not found"));
        if (!entry.isActive()) {
            throw new ConflictException("Watchlist entry is already inactive");
        }
        entry.setActive(false);
        audit.record(actor, AuditActions.WATCHLIST_DEACTIVATED, AuditActions.WATCHLIST, entry.getId().toString(),
                entry.getSite(), note.trim());
        return mapper.watchlist(entry);
    }
}
