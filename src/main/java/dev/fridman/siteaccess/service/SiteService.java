package dev.fridman.siteaccess.service;

import dev.fridman.siteaccess.domain.AuditActions;
import dev.fridman.siteaccess.domain.BusinessRuleException;
import dev.fridman.siteaccess.domain.ConflictException;
import dev.fridman.siteaccess.domain.NotFoundException;
import dev.fridman.siteaccess.domain.Site;
import dev.fridman.siteaccess.domain.Zone;
import dev.fridman.siteaccess.repository.SiteRepository;
import dev.fridman.siteaccess.repository.ZoneRepository;
import dev.fridman.siteaccess.security.CurrentUser;
import dev.fridman.siteaccess.web.ResponseMapper;
import dev.fridman.siteaccess.web.dto.SiteDtos.CreateSiteRequest;
import dev.fridman.siteaccess.web.dto.SiteDtos.CreateZoneRequest;
import dev.fridman.siteaccess.web.dto.SiteDtos.SiteResponse;
import dev.fridman.siteaccess.web.dto.SiteDtos.ZoneResponse;
import java.time.DateTimeException;
import java.time.ZoneId;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class SiteService {

    private final SiteRepository sites;
    private final ZoneRepository zones;
    private final CurrentUser currentUser;
    private final AuditService audit;
    private final ResponseMapper mapper;

    @Transactional(readOnly = true)
    public List<SiteResponse> list() {
        currentUser.require();
        return sites.findAll().stream().map(mapper::site).toList();
    }

    @Transactional(readOnly = true)
    public SiteResponse get(Long id) {
        currentUser.require();
        return mapper.site(load(id));
    }

    @Transactional
    public SiteResponse create(CreateSiteRequest request) {
        var actor = currentUser.require();
        String code = normalizeCode(request.code());
        if (sites.findByCodeIgnoreCase(code).isPresent()) {
            throw new ConflictException("Site code already exists");
        }
        String timezone = canonicalTimezone(request.timezone());
        Site site = new Site();
        site.setCode(code);
        site.setName(request.name().trim());
        site.setAddress(Texts.blankToNull(request.address()));
        site.setTimezone(timezone);
        sites.save(site);
        audit.record(actor, AuditActions.SITE_CREATED, AuditActions.SITE, site.getId().toString(), site, code);
        return mapper.site(site);
    }

    @Transactional(readOnly = true)
    public List<ZoneResponse> listZones(Long siteId) {
        currentUser.require();
        load(siteId);
        return zones.findBySite_IdOrderByCodeAsc(siteId).stream().map(mapper::zone).toList();
    }

    @Transactional
    public ZoneResponse createZone(Long siteId, CreateZoneRequest request) {
        var actor = currentUser.require();
        Site site = load(siteId);
        String code = normalizeCode(request.code());
        boolean taken = zones.findBySite_IdOrderByCodeAsc(siteId).stream()
                .anyMatch(zone -> zone.getCode().equals(code));
        if (taken) {
            throw new ConflictException("Zone code already exists on this site");
        }
        Zone zone = new Zone();
        zone.setSite(site);
        zone.setCode(code);
        zone.setName(request.name().trim());
        zone.setSensitivity(request.sensitivity());
        zone.setEscortRequired(request.escortRequired());
        zones.save(zone);
        audit.record(actor, AuditActions.ZONE_CREATED, AuditActions.ZONE, zone.getId().toString(), site, code);
        return mapper.zone(zone);
    }

    public Site load(Long id) {
        return sites.findById(id).orElseThrow(() -> new NotFoundException("Site " + id + " was not found"));
    }

    private static String normalizeCode(String raw) {
        String code = Texts.upperCode(raw);
        if (code == null || !code.matches("^[A-Z0-9][A-Z0-9_-]{1,31}$")) {
            throw new BusinessRuleException("CODE_INVALID", "Code must be 2-32 characters: letters, digits, '_' or '-'");
        }
        return code;
    }

    private static String canonicalTimezone(String raw) {
        try {
            return ZoneId.of(raw.trim()).getId();
        } catch (DateTimeException exception) {
            throw new BusinessRuleException("TIMEZONE_INVALID", "Unknown timezone: " + raw);
        }
    }
}
