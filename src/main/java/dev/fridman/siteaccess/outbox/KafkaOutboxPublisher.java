package dev.fridman.siteaccess.outbox;

import dev.fridman.siteaccess.config.OutboxProperties;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(prefix = "app.kafka", name = "enabled", havingValue = "true")
public class KafkaOutboxPublisher implements OutboxMessagePublisher {

    private final KafkaTemplate<String, String> kafka;
    private final OutboxProperties properties;

    public KafkaOutboxPublisher(KafkaTemplate<String, String> outboxKafkaTemplate, OutboxProperties properties) {
        this.kafka = outboxKafkaTemplate;
        this.properties = properties;
    }

    @Override
    public void publish(OutboxEvent event) {
        ProducerRecord<String, String> record = new ProducerRecord<>(
                event.getTopic(), event.getMessageKey(), event.getPayload());
        record.headers().add(
                EventHeaders.EVENT_ID,
                event.getEventId().toString().getBytes(StandardCharsets.UTF_8));
        try {
            long awaitMs = Math.max(properties.publishTimeoutMs(), 10_000L);
            kafka.send(record).get(awaitMs, TimeUnit.MILLISECONDS);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while publishing outbox event " + event.getEventId(), exception);
        } catch (ExecutionException | TimeoutException exception) {
            throw new IllegalStateException("Failed to publish outbox event " + event.getEventId(), exception);
        }
    }
}
