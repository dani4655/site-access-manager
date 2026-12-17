package dev.fridman.siteaccess.job;

import dev.fridman.siteaccess.audit.AuditCheckpointService;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.scheduling.enabled", havingValue = "true", matchIfMissing = true)
public class AuditCheckpointJob {

    private final AuditCheckpointService checkpoints;

    @Scheduled(fixedDelayString = "${app.audit.checkpoint-scan-ms:15000}")
    public void checkpoint() {
        checkpoints.writeIfDue();
    }
}
