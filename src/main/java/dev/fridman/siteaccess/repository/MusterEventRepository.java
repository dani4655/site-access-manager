package dev.fridman.siteaccess.repository;

import dev.fridman.siteaccess.domain.MusterEvent;
import dev.fridman.siteaccess.domain.MusterStatus;
import jakarta.persistence.LockModeType;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface MusterEventRepository extends JpaRepository<MusterEvent, Long> {

    Optional<MusterEvent> findByIdAndSite_Id(Long id, Long siteId);

    boolean existsBySite_IdAndStatus(Long siteId, MusterStatus status);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select m from MusterEvent m where m.id = :id")
    Optional<MusterEvent> lockById(@Param("id") Long id);
}
