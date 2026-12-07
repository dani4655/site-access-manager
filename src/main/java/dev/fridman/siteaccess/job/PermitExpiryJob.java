package dev.fridman.siteaccess.job;

import dev.fridman.siteaccess.service.PermitService;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.scheduling.enabled", havingValue = "true", matchIfMissing = true)
public class PermitExpiryJob {

    private static final Logger log = LoggerFactory.getLogger(PermitExpiryJob.class);

    private final PermitService permits;

    @Scheduled(fixedDelayString = "${app.expiry-scan-ms:60000}")
    public void expireDuePermits() {
        int expired = permits.expireDue();
        if (expired > 0) {
            log.info("Marked {} approved permits as expired", expired);
        }
    }
}
