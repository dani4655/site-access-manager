package dev.fridman.siteaccess.repository;

import dev.fridman.siteaccess.domain.SafetyTraining;
import java.util.Collection;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface SafetyTrainingRepository extends JpaRepository<SafetyTraining, Long> {

    List<SafetyTraining> findByPerson_IdOrderByValidUntilDesc(Long personId);

    @Query("""
            select t from SafetyTraining t
            where t.person.id in :personIds
            order by t.person.id, t.validUntil desc
            """)
    List<SafetyTraining> findByPersonIds(@Param("personIds") Collection<Long> personIds);
}
