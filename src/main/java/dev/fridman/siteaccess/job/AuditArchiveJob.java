package dev.fridman.siteaccess.job;

import dev.fridman.siteaccess.audit.archive.AuditArchiveExportResult;
import dev.fridman.siteaccess.audit.archive.AuditArchiveService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "app.scheduling.enabled", havingValue = "true", matchIfMissing = true)
@ConditionalOnProperty(prefix = "app.audit.archive", name = "enabled", havingValue = "true")
public class AuditArchiveJob {

    private static final Logger log = LoggerFactory.getLogger(AuditArchiveJob.class);

    private final AuditArchiveService archive;

    public AuditArchiveJob(AuditArchiveService archive) {
        this.archive = archive;
    }

    @Scheduled(cron = "${app.audit.archive.cron:0 15 0 * * *}", zone = "UTC")
    public void exportPreviousUtcDay() {
        AuditArchiveExportResult result = archive.archivePreviousUtcDay();
        if (AuditArchiveExportResult.LOCKED_OUT.equals(result.outcome())) {
            log.info("Skipped audit archive for {}; another replica holds the lock", result.date());
            return;
        }
        log.info("Audit archive {} outcome={} records={}", result.date(), result.outcome(), result.recordCount());
    }
}
