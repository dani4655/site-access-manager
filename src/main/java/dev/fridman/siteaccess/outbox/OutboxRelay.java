package dev.fridman.siteaccess.outbox;

import dev.fridman.siteaccess.config.OutboxProperties;
import java.time.Clock;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "app.kafka", name = "enabled", havingValue = "true")
public class OutboxRelay {

    private final OutboxEventRepository events;
    private final OutboxDispatch dispatch;
    private final OutboxProperties properties;
    private final Clock clock;

    public int drain() {
        var due = events.findDueIds(
                OutboxStatus.PENDING,
                clock.instant(),
                PageRequest.of(0, Math.max(properties.batchSize(), 1)));
        int sent = 0;
        for (Long id : due) {
            if (dispatch.publishOne(id)) {
                sent++;
            }
        }
        return sent;
    }
}
