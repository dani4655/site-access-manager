package dev.fridman.siteaccess.outbox;

import jakarta.persistence.LockModeType;
import jakarta.persistence.QueryHint;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.QueryHints;
import org.springframework.data.repository.query.Param;

public interface OutboxEventRepository extends JpaRepository<OutboxEvent, Long> {

    long countByStatus(OutboxStatus status);

    Optional<OutboxEvent> findFirstByMessageKeyOrderByIdDesc(String messageKey);

    List<OutboxEvent> findByMessageKeyOrderByIdAsc(String messageKey);

    @Query("""
            select min(e.createdAt) from OutboxEvent e
            where e.status = :status
            """)
    Instant oldestCreatedAt(@Param("status") OutboxStatus status);

    @Query("""
            select e.id from OutboxEvent e
            where e.status = :status
              and e.nextAttemptAt <= :now
            order by e.id asc
            """)
    List<Long> findDueIds(@Param("status") OutboxStatus status, @Param("now") Instant now, Pageable pageable);

    /**
     * {@code jakarta.persistence.lock.timeout = -2} is Hibernate {@code SKIP LOCKED}.
     * A replica that loses the race gets an empty result and leaves the row for the holder.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @QueryHints(@QueryHint(name = "jakarta.persistence.lock.timeout", value = "-2"))
    @Query("select e from OutboxEvent e where e.id = :id")
    Optional<OutboxEvent> lockById(@Param("id") Long id);

    boolean existsByStatusAndMessageKeyAndIdLessThan(OutboxStatus status, String messageKey, Long id);
}
