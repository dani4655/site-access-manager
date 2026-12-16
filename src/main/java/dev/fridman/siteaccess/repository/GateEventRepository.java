package dev.fridman.siteaccess.repository;

import dev.fridman.siteaccess.domain.GateEvent;
import dev.fridman.siteaccess.domain.GateEventType;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface GateEventRepository extends JpaRepository<GateEvent, Long> {

    long countByPerson_IdAndEventType(Long personId, GateEventType eventType);

    /**
     * Event types are literals so PostgreSQL can use the partial movement index.
     * A bind-parameter {@code IN} list does not imply that index predicate.
     */
    @Query(value = """
            select event_type
            from gate_event
            where site_id = :siteId
              and person_id = :personId
              and event_type in ('CHECK_IN', 'CHECK_OUT')
            order by occurred_at desc, id desc
            limit 1
            """, nativeQuery = true)
    List<String> findLatestMovementType(@Param("siteId") long siteId, @Param("personId") long personId);

    Optional<GateEvent> findFirstBySite_IdAndPerson_IdAndEventTypeInOrderByOccurredAtDescIdDesc(
            Long siteId, Long personId, Collection<GateEventType> types);
}
