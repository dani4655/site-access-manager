package dev.fridman.siteaccess.outbox;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.fridman.siteaccess.domain.GateEvent;
import dev.fridman.siteaccess.domain.Permit;
import dev.fridman.siteaccess.tracing.TraceContext;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class OutboxService {

    private final OutboxEventRepository events;
    private final ObjectMapper json;
    private final Clock clock;
    private final TraceContext traces;

    @Transactional(propagation = Propagation.MANDATORY)
    public void appendGate(GateEvent event) {
        UUID eventId = UUID.randomUUID();
        SiteEventPayload payload = SiteEventPayload.gate(eventId, event);
        save(eventId, payload.eventType(), EventTopics.GATE_EVENTS, payload.personRef(), payload);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void appendPermit(Permit permit, String eventType, String reason, Instant occurredAt) {
        UUID eventId = UUID.randomUUID();
        SiteEventPayload payload = SiteEventPayload.permit(eventId, permit, eventType, reason, occurredAt);
        save(eventId, eventType, EventTopics.PERMIT_EVENTS, payload.personRef(), payload);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void appendMuster(MusterEventPayload payload) {
        save(payload.eventId(), payload.eventType(), EventTopics.MUSTER_EVENTS, payload.messageKey(), payload);
    }

    private void save(UUID eventId, String eventType, String topic, String messageKey, Object payload) {
        OutboxEvent row = new OutboxEvent();
        row.setEventId(eventId);
        row.setEventType(eventType);
        row.setTopic(topic);
        row.setMessageKey(messageKey);
        row.setPayload(write(eventId, payload));
        row.setStatus(OutboxStatus.PENDING);
        row.setAttempts(0);
        Instant now = clock.instant();
        row.setCreatedAt(now);
        row.setNextAttemptAt(now);
        TraceContext.Captured captured = traces.capture();
        row.setTraceparent(captured.traceparent());
        row.setTracestate(captured.tracestate());
        events.save(row);
    }

    private String write(UUID eventId, Object payload) {
        try {
            return json.writeValueAsString(payload);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Could not serialize outbox event " + eventId, exception);
        }
    }
}
