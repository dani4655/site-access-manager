package dev.fridman.siteaccess.outbox;

import static org.assertj.core.api.Assertions.assertThat;

import dev.fridman.siteaccess.support.AbstractIntegrationTest;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.kafka.core.KafkaTemplate;

class KafkaDisabledTest extends AbstractIntegrationTest {

    @Autowired
    ObjectProvider<KafkaTemplate<String, String>> kafka;

    @Autowired
    ObjectProvider<OutboxRelay> relay;

    @Autowired
    OutboxEventRepository outbox;

    @Test
    void appStartsWithoutABrokerAndStillRecordsTheOutbox() throws Exception {
        assertThat(kafka.getIfAvailable()).isNull();
        assertThat(relay.getIfAvailable()).isNull();

        World world = newWorld();
        long visitorId = visitor(world, "Nia");
        train(world.managerToken, visitorId, "SITE_INDUCTION", LocalDate.now().plusDays(30));
        requestPermit(world.hostToken, world, visitorId, List.of(world.productionId), Instant.now().plus(4, ChronoUnit.HOURS));

        OutboxEvent row = outbox.findFirstByMessageKeyOrderByIdDesc(Long.toString(visitorId)).orElseThrow();
        assertThat(row.getStatus()).isEqualTo(OutboxStatus.PENDING);
        assertThat(row.getTopic()).isEqualTo(EventTopics.PERMIT_EVENTS);
        assertThat(row.getEventType()).isEqualTo(SiteEventPayload.PERMIT_REQUESTED);
        assertThat(json.readTree(row.getPayload()).get("eventId").asString()).isEqualTo(row.getEventId().toString());
    }
}
