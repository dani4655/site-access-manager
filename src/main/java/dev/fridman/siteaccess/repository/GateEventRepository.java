package dev.fridman.siteaccess.repository;

import dev.fridman.siteaccess.domain.GateEvent;
import dev.fridman.siteaccess.domain.GateEventType;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface GateEventRepository extends JpaRepository<GateEvent, Long> {

    @Query("""
            select e from GateEvent e
            where e.site.id = :siteId
              and e.eventType in :movement
              and e.id = (
                  select max(e2.id) from GateEvent e2
                  where e2.site.id = :siteId
                    and e2.person.id = e.person.id
                    and e2.eventType in :movement
              )
              and e.eventType = :checkIn
            order by e.occurredAt desc
            """)
    List<GateEvent> findOpenVisits(
            @Param("siteId") Long siteId,
            @Param("movement") Collection<GateEventType> movement,
            @Param("checkIn") GateEventType checkIn);

    Optional<GateEvent> findFirstBySite_IdAndPerson_IdAndEventTypeInOrderByOccurredAtDescIdDesc(
            Long siteId, Long personId, Collection<GateEventType> types);

    List<GateEvent> findBySite_IdAndOccurredAtGreaterThanEqualAndOccurredAtLessThanOrderByOccurredAtAsc(
            Long siteId, Instant start, Instant end);
}
