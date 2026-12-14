package dev.fridman.siteaccess.repository;

import dev.fridman.siteaccess.domain.WatchlistEntry;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface WatchlistRepository extends JpaRepository<WatchlistEntry, Long>, JpaSpecificationExecutor<WatchlistEntry> {

    @Query("""
            select w from WatchlistEntry w
            where w.active = true
              and w.person.id = :personId
              and (w.site is null or w.site.id = :siteId)
              and w.activeFrom <= :windowEnd
              and (w.activeUntil is null or w.activeUntil >= :windowStart)
            order by w.activeFrom desc
            """)
    List<WatchlistEntry> findApplicable(
            @Param("personId") Long personId,
            @Param("siteId") Long siteId,
            @Param("windowStart") Instant windowStart,
            @Param("windowEnd") Instant windowEnd);

    @Query("""
            select w from WatchlistEntry w
            where w.active = true
              and w.person.id in :personIds
              and (w.site is null or w.site.id = :siteId)
            order by w.person.id, w.activeFrom desc, w.id desc
            """)
    List<WatchlistEntry> findActiveForPeople(
            @Param("personIds") Collection<Long> personIds,
            @Param("siteId") Long siteId);
}
