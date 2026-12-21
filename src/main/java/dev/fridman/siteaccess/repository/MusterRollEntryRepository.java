package dev.fridman.siteaccess.repository;

import dev.fridman.siteaccess.domain.MusterRollEntry;
import jakarta.persistence.LockModeType;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface MusterRollEntryRepository extends JpaRepository<MusterRollEntry, Long> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            select e from MusterRollEntry e
            where e.muster.id = :musterId and e.person.id = :personId
            """)
    Optional<MusterRollEntry> lockByMusterAndPerson(@Param("musterId") Long musterId, @Param("personId") Long personId);
}
