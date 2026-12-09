package dev.fridman.siteaccess.job;

import dev.fridman.siteaccess.outbox.OutboxRelay;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "app.scheduling.enabled", havingValue = "true", matchIfMissing = true)
public class OutboxRelayJob {

    private static final Logger log = LoggerFactory.getLogger(OutboxRelayJob.class);

    private final ObjectProvider<OutboxRelay> relay;

    public OutboxRelayJob(ObjectProvider<OutboxRelay> relay) {
        this.relay = relay;
    }

    @Scheduled(fixedDelayString = "${app.outbox.poll-ms:1000}")
    public void publishPending() {
        relay.ifAvailable(outbox -> {
            int sent = outbox.drain();
            if (sent > 0) {
                log.info("Published {} outbox events", sent);
            }
        });
    }
}
