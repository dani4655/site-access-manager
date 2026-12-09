-- Transactional outbox. A row is inserted in the same database transaction as the
-- gate event or permit status change it describes. The relay publishes it later.
CREATE TABLE outbox_event (
    id              BIGSERIAL PRIMARY KEY,
    event_id        UUID         NOT NULL,
    event_type      VARCHAR(64)  NOT NULL,
    topic           VARCHAR(128) NOT NULL,
    message_key     VARCHAR(64)  NOT NULL,
    payload         JSONB        NOT NULL,
    status          VARCHAR(16)  NOT NULL DEFAULT 'PENDING',
    attempts        INTEGER      NOT NULL DEFAULT 0,
    next_attempt_at TIMESTAMPTZ  NOT NULL DEFAULT now(),
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    sent_at         TIMESTAMPTZ,
    last_error      VARCHAR(1000),
    CONSTRAINT outbox_event_id_unique UNIQUE (event_id),
    CONSTRAINT outbox_status_chk CHECK (status IN ('PENDING', 'SENT')),
    CONSTRAINT outbox_attempts_chk CHECK (attempts >= 0)
);

CREATE INDEX idx_outbox_pending_due
    ON outbox_event (next_attempt_at, id)
    WHERE status = 'PENDING';

CREATE INDEX idx_outbox_pending_key
    ON outbox_event (message_key, id)
    WHERE status = 'PENDING';
