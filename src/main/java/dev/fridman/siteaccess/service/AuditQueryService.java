package dev.fridman.siteaccess.service;

import dev.fridman.siteaccess.domain.AuditLog;
import dev.fridman.siteaccess.repository.AuditLogRepository;
import dev.fridman.siteaccess.security.CurrentUser;
import dev.fridman.siteaccess.web.ResponseMapper;
import dev.fridman.siteaccess.web.dto.AuditDtos.AuditResponse;
import dev.fridman.siteaccess.web.dto.PageResponse;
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
public class AuditQueryService {

    private final AuditLogRepository logs;
    private final CurrentUser currentUser;
    private final ResponseMapper mapper;

    @Transactional(readOnly = true)
    public PageResponse<AuditResponse> search(String entityType, String entityId, Long siteId, String action, int page, int size) {
        currentUser.require();
        Specification<AuditLog> spec = (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            if (entityType != null && !entityType.isBlank()) {
                predicates.add(cb.equal(root.get("entityType"), entityType.trim()));
            }
            if (entityId != null && !entityId.isBlank()) {
                predicates.add(cb.equal(root.get("entityId"), entityId.trim()));
            }
            if (siteId != null) {
                predicates.add(cb.equal(root.get("site").get("id"), siteId));
            }
            if (action != null && !action.isBlank()) {
                predicates.add(cb.equal(root.get("action"), action.trim()));
            }
            if (predicates.isEmpty()) {
                return cb.conjunction();
            }
            return cb.and(predicates.toArray(Predicate[]::new));
        };
        return PageResponse.of(logs.findAll(spec, Pages.of(page, size, Sort.by(Sort.Direction.DESC, "occurredAt", "id")))
                .map(mapper::audit));
    }
}
