package dev.fridman.siteaccess.outbox;

import dev.fridman.siteaccess.config.OutboxProperties;
import dev.fridman.siteaccess.tracing.TraceContext;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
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
    private final TraceContext traces;

    public KafkaOutboxPublisher(
            KafkaTemplate<String, String> outboxKafkaTemplate,
            OutboxProperties properties,
            TraceContext traces) {
        this.kafka = outboxKafkaTemplate;
        this.properties = properties;
        this.traces = traces;
    }

    @Override
    public void publish(OutboxEvent event) {
        ProducerRecord<String, String> record = new ProducerRecord<>(
                event.getTopic(), event.getMessageKey(), event.getPayload());
        record.headers().add(
                EventHeaders.EVENT_ID,
                event.getEventId().toString().getBytes(StandardCharsets.UTF_8));
        injectTraceHeaders(record);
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

    void injectTraceHeaders(ProducerRecord<String, String> record) {
        Map<String, String> carrier = new LinkedHashMap<>();
        traces.inject(carrier);
        addHeader(record, EventHeaders.TRACEPARENT, carrier.get(TraceContext.TRACEPARENT));
        addHeader(record, EventHeaders.TRACESTATE, carrier.get(TraceContext.TRACESTATE));
    }

    private static void addHeader(ProducerRecord<String, String> record, String name, String value) {
        if (value == null || value.isBlank()) {
            return;
        }
        record.headers().add(name, value.getBytes(StandardCharsets.UTF_8));
    }
}
