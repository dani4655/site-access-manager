package dev.fridman.siteaccess.service;

import dev.fridman.siteaccess.audit.AuditCanonicalSerializer;
import dev.fridman.siteaccess.audit.AuditChainAppender;
import dev.fridman.siteaccess.domain.AuditActions;
import dev.fridman.siteaccess.domain.AuditLog;
import dev.fridman.siteaccess.domain.Site;
import dev.fridman.siteaccess.domain.UserAccount;
import dev.fridman.siteaccess.repository.AuditLogRepository;
import dev.fridman.siteaccess.repository.UserAccountRepository;
import java.time.Clock;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class AuditService {

    private static final int DETAIL_LIMIT = 1000;

    private final AuditLogRepository repository;
    private final UserAccountRepository users;
    private final AuditChainAppender chain;
    private final Clock clock;

    @Transactional
    public void record(UserAccount actor, String action, String entityType, String entityId, Site site, String detail) {
        save(actor, action, entityType, entityId, site, detail);
    }

    /**
     * Used when the surrounding transaction is about to roll back, so a blocked decision is still recorded.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordCommitted(UserAccount actor, String action, String entityType, String entityId, Site site, String detail) {
        save(actor, action, entityType, entityId, site, detail);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordLoginLocked(String username, String detail) {
        UserAccount actor = users.findByUsername(username).orElse(null);
        String entityId = username.length() <= 64 ? username : username.substring(0, 64);
        save(actor, AuditActions.LOGIN_LOCKED, AuditActions.USER, entityId, null, detail);
    }

    private void save(UserAccount actor, String action, String entityType, String entityId, Site site, String detail) {
        AuditLog log = new AuditLog();
        log.setOccurredAt(AuditCanonicalSerializer.micros(clock.instant()));
        log.setActor(actor);
        log.setAction(action);
        log.setEntityType(entityType);
        log.setEntityId(entityId);
        log.setSite(site);
        log.setDetail(truncate(detail));
        chain.stamp(log);
        repository.save(log);
    }

    private static String truncate(String detail) {
        if (detail == null || detail.length() <= DETAIL_LIMIT) {
            return detail;
        }
        return detail.substring(0, DETAIL_LIMIT);
    }
}
