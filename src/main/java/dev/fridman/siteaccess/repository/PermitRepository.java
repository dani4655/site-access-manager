package dev.fridman.siteaccess.repository;

import dev.fridman.siteaccess.domain.Permit;
import dev.fridman.siteaccess.domain.PermitStatus;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface PermitRepository extends JpaRepository<Permit, Long>, JpaSpecificationExecutor<Permit> {

    @EntityGraph(attributePaths = {"site", "subject", "host", "zones", "requestedBy", "decidedBy"})
    Optional<Permit> findByReference(String reference);

    @EntityGraph(attributePaths = {"site", "subject", "host", "zones", "requestedBy", "decidedBy"})
    @Query("select p from Permit p where p.id = :id")
    Optional<Permit> findDetailedById(@Param("id") Long id);

    /**
     * Claims due permits for this transaction. Concurrent replicas skip rows another
     * sweep already holds, so two expiry jobs cannot both append {@code PERMIT_EXPIRED}.
     */
    @Query(value = """
            SELECT id FROM permit
            WHERE status = :status AND valid_until < :now
            ORDER BY id
            FOR UPDATE SKIP LOCKED
            """, nativeQuery = true)
    List<Long> lockDueForExpiry(@Param("status") String status, @Param("now") Instant now);

    @EntityGraph(attributePaths = {"site", "subject", "host", "zones", "requestedBy", "decidedBy"})
    @Query("""
            select distinct p from Permit p
            where p.site.id = :siteId
              and p.status = :status
              and p.validUntil > :now
              and p.validUntil <= :until
            order by p.validUntil asc
            """)
    List<Permit> findExpiring(
            @Param("siteId") Long siteId,
            @Param("status") PermitStatus status,
            @Param("now") Instant now,
            @Param("until") Instant until);

    @Query(value = "select nextval('permit_ref_seq')", nativeQuery = true)
    Number nextReferenceSequence();
}
