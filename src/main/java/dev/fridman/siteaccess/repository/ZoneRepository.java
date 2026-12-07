package dev.fridman.siteaccess.repository;

import dev.fridman.siteaccess.domain.Zone;
import java.util.Collection;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ZoneRepository extends JpaRepository<Zone, Long> {

    List<Zone> findBySite_IdOrderByCodeAsc(Long siteId);

    List<Zone> findBySite_IdAndIdIn(Long siteId, Collection<Long> ids);
}
