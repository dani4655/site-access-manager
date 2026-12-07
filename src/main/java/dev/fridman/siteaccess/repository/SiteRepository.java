package dev.fridman.siteaccess.repository;

import dev.fridman.siteaccess.domain.Site;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface SiteRepository extends JpaRepository<Site, Long> {

    Optional<Site> findByCodeIgnoreCase(String code);
}
