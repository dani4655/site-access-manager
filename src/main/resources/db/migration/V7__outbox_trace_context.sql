-- Preserve the W3C trace that created the outbox row. The relay restores it
-- when it publishes, so the Kafka hop stays on the same trace as the gate call.
ALTER TABLE outbox_event
    ADD COLUMN traceparent VARCHAR(55),
    ADD COLUMN tracestate VARCHAR(512);
