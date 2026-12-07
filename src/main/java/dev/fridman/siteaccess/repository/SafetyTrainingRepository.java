package dev.fridman.siteaccess.repository;

import dev.fridman.siteaccess.domain.SafetyTraining;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface SafetyTrainingRepository extends JpaRepository<SafetyTraining, Long> {

    List<SafetyTraining> findByPerson_IdOrderByValidUntilDesc(Long personId);
}
