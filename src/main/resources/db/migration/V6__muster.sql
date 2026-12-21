-- Emergency muster / evacuation roll-call.
-- At most one ACTIVE muster per site. Roll entries are unique per person on that muster.

CREATE TABLE muster_event (
    id               BIGSERIAL PRIMARY KEY,
    site_id          BIGINT       NOT NULL REFERENCES site (id),
    reason           VARCHAR(500) NOT NULL,
    status           VARCHAR(16)  NOT NULL,
    triggered_by_id  BIGINT       NOT NULL REFERENCES app_user (id),
    triggered_at     TIMESTAMPTZ  NOT NULL,
    closed_by_id     BIGINT REFERENCES app_user (id),
    closed_at        TIMESTAMPTZ,
    total_headcount  INTEGER      NOT NULL,
    version          BIGINT       NOT NULL DEFAULT 0,
    CONSTRAINT muster_event_status_chk CHECK (status IN ('ACTIVE', 'CLOSED')),
    CONSTRAINT muster_event_headcount_chk CHECK (total_headcount >= 0),
    CONSTRAINT muster_event_closed_chk CHECK (
        (status = 'ACTIVE' AND closed_by_id IS NULL AND closed_at IS NULL)
        OR (status = 'CLOSED' AND closed_by_id IS NOT NULL AND closed_at IS NOT NULL)
    )
);

CREATE UNIQUE INDEX muster_event_one_active_per_site
    ON muster_event (site_id)
    WHERE status = 'ACTIVE';

CREATE INDEX idx_muster_event_site_triggered
    ON muster_event (site_id, triggered_at DESC);

CREATE TABLE muster_roll_entry (
    id                  BIGSERIAL PRIMARY KEY,
    muster_id           BIGINT       NOT NULL REFERENCES muster_event (id),
    person_id           BIGINT       NOT NULL REFERENCES person (id),
    last_known_zone_id  BIGINT REFERENCES zone (id),
    checked_in_at       TIMESTAMPTZ,
    status              VARCHAR(32)  NOT NULL,
    muster_point        VARCHAR(120),
    accounted_by_id     BIGINT REFERENCES app_user (id),
    accounted_at        TIMESTAMPTZ,
    notes               VARCHAR(500),
    late_discovered     BOOLEAN      NOT NULL DEFAULT FALSE,
    version             BIGINT       NOT NULL DEFAULT 0,
    CONSTRAINT muster_roll_entry_unique UNIQUE (muster_id, person_id),
    CONSTRAINT muster_roll_status_chk CHECK (status IN ('MISSING', 'ACCOUNTED_FOR', 'ASSISTANCE_NEEDED')),
    CONSTRAINT muster_roll_accounted_chk CHECK (
        (status = 'MISSING' AND muster_point IS NULL AND accounted_by_id IS NULL AND accounted_at IS NULL)
        OR (status IN ('ACCOUNTED_FOR', 'ASSISTANCE_NEEDED')
            AND muster_point IS NOT NULL
            AND accounted_by_id IS NOT NULL
            AND accounted_at IS NOT NULL)
    )
);

CREATE INDEX idx_muster_roll_muster_status
    ON muster_roll_entry (muster_id, status);

CREATE INDEX idx_muster_roll_muster_zone
    ON muster_roll_entry (muster_id, last_known_zone_id);
