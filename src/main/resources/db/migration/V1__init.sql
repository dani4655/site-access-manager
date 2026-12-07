CREATE TABLE site (
    id         BIGSERIAL PRIMARY KEY,
    code       VARCHAR(32)  NOT NULL,
    name       VARCHAR(200) NOT NULL,
    address    VARCHAR(500),
    timezone   VARCHAR(64)  NOT NULL,
    created_at TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT site_code_unique UNIQUE (code)
);

CREATE TABLE zone (
    id              BIGSERIAL PRIMARY KEY,
    site_id         BIGINT       NOT NULL REFERENCES site (id),
    code            VARCHAR(32)  NOT NULL,
    name            VARCHAR(200) NOT NULL,
    sensitivity     VARCHAR(32)  NOT NULL,
    escort_required BOOLEAN      NOT NULL DEFAULT FALSE,
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT zone_site_code_unique UNIQUE (site_id, code),
    CONSTRAINT zone_sensitivity_chk CHECK (sensitivity IN ('PUBLIC', 'CONTROLLED', 'RESTRICTED', 'CRITICAL'))
);

CREATE TABLE person (
    id              BIGSERIAL PRIMARY KEY,
    person_type     VARCHAR(32)  NOT NULL,
    full_name       VARCHAR(200) NOT NULL,
    email           VARCHAR(200),
    phone           VARCHAR(40),
    company         VARCHAR(200),
    document_id     VARCHAR(64),
    employee_number VARCHAR(64),
    department      VARCHAR(120),
    job_title       VARCHAR(120),
    active          BOOLEAN      NOT NULL DEFAULT TRUE,
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT person_type_chk CHECK (person_type IN ('EMPLOYEE', 'VISITOR', 'CONTRACTOR'))
);

CREATE UNIQUE INDEX person_email_unique ON person (lower(email)) WHERE email IS NOT NULL;
CREATE UNIQUE INDEX person_employee_number_unique ON person (employee_number) WHERE employee_number IS NOT NULL;

CREATE TABLE app_user (
    id            BIGSERIAL PRIMARY KEY,
    username      VARCHAR(80)  NOT NULL,
    password_hash VARCHAR(100) NOT NULL,
    role          VARCHAR(32)  NOT NULL,
    person_id     BIGINT REFERENCES person (id),
    enabled       BOOLEAN      NOT NULL DEFAULT TRUE,
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT app_user_username_unique UNIQUE (username),
    CONSTRAINT app_user_role_chk CHECK (role IN ('ADMIN', 'SECURITY_MANAGER', 'GUARD', 'HOST_EMPLOYEE')),
    CONSTRAINT app_user_person_unique UNIQUE (person_id)
);

CREATE TABLE safety_training (
    id              BIGSERIAL PRIMARY KEY,
    person_id       BIGINT      NOT NULL REFERENCES person (id),
    training_code   VARCHAR(64) NOT NULL,
    completed_on    DATE        NOT NULL,
    valid_until     DATE        NOT NULL,
    certificate_ref VARCHAR(80),
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT safety_training_code_chk CHECK (training_code IN ('SITE_INDUCTION', 'RESTRICTED_AREA')),
    CONSTRAINT safety_training_dates_chk CHECK (valid_until >= completed_on)
);

CREATE SEQUENCE permit_ref_seq START WITH 1 INCREMENT BY 1;

CREATE TABLE permit (
    id              BIGSERIAL PRIMARY KEY,
    reference       VARCHAR(32)  NOT NULL,
    site_id         BIGINT       NOT NULL REFERENCES site (id),
    subject_id      BIGINT       NOT NULL REFERENCES person (id),
    host_id         BIGINT       NOT NULL REFERENCES person (id),
    purpose         VARCHAR(500) NOT NULL,
    status          VARCHAR(32)  NOT NULL,
    valid_from      TIMESTAMPTZ  NOT NULL,
    valid_until     TIMESTAMPTZ  NOT NULL,
    requested_by_id BIGINT       NOT NULL REFERENCES app_user (id),
    decided_by_id   BIGINT REFERENCES app_user (id),
    decided_at      TIMESTAMPTZ,
    decision_note   VARCHAR(500),
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT permit_reference_unique UNIQUE (reference),
    CONSTRAINT permit_status_chk CHECK (status IN ('REQUESTED', 'APPROVED', 'REJECTED', 'EXPIRED', 'REVOKED')),
    CONSTRAINT permit_window_chk CHECK (valid_until > valid_from),
    CONSTRAINT permit_host_not_subject_chk CHECK (subject_id <> host_id)
);

CREATE TABLE permit_zone (
    permit_id BIGINT NOT NULL REFERENCES permit (id),
    zone_id   BIGINT NOT NULL REFERENCES zone (id),
    PRIMARY KEY (permit_id, zone_id)
);

CREATE TABLE gate_event (
    id             BIGSERIAL PRIMARY KEY,
    site_id        BIGINT      NOT NULL REFERENCES site (id),
    person_id      BIGINT      NOT NULL REFERENCES person (id),
    permit_id      BIGINT REFERENCES permit (id),
    zone_id        BIGINT REFERENCES zone (id),
    event_type     VARCHAR(32) NOT NULL,
    gate_name      VARCHAR(80) NOT NULL,
    occurred_at    TIMESTAMPTZ NOT NULL,
    recorded_by_id BIGINT      NOT NULL REFERENCES app_user (id),
    note           VARCHAR(500),
    denial_reason  VARCHAR(64),
    CONSTRAINT gate_event_type_chk CHECK (event_type IN ('CHECK_IN', 'CHECK_OUT', 'DENIED'))
);

CREATE TABLE watchlist_entry (
    id           BIGSERIAL PRIMARY KEY,
    person_id    BIGINT       NOT NULL REFERENCES person (id),
    site_id      BIGINT REFERENCES site (id),
    severity     VARCHAR(16)  NOT NULL,
    reason       VARCHAR(500) NOT NULL,
    active_from  TIMESTAMPTZ  NOT NULL,
    active_until TIMESTAMPTZ,
    active       BOOLEAN      NOT NULL DEFAULT TRUE,
    created_by_id BIGINT      NOT NULL REFERENCES app_user (id),
    created_at   TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT watchlist_severity_chk CHECK (severity IN ('WATCH', 'DENY')),
    CONSTRAINT watchlist_window_chk CHECK (active_until IS NULL OR active_until > active_from)
);

CREATE TABLE audit_log (
    id          BIGSERIAL PRIMARY KEY,
    occurred_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    actor_id    BIGINT REFERENCES app_user (id),
    action      VARCHAR(64) NOT NULL,
    entity_type VARCHAR(64) NOT NULL,
    entity_id   VARCHAR(64),
    site_id     BIGINT REFERENCES site (id),
    detail      VARCHAR(1000)
);

CREATE INDEX idx_permit_status_until ON permit (status, valid_until);
CREATE INDEX idx_permit_site ON permit (site_id);
CREATE INDEX idx_permit_subject ON permit (subject_id);
CREATE INDEX idx_permit_host ON permit (host_id);
CREATE INDEX idx_gate_event_site_time ON gate_event (site_id, occurred_at);
CREATE INDEX idx_gate_event_person ON gate_event (person_id, occurred_at DESC, id DESC);
CREATE INDEX idx_training_person ON safety_training (person_id, training_code);
CREATE INDEX idx_watchlist_person ON watchlist_entry (person_id, active);
CREATE INDEX idx_audit_entity ON audit_log (entity_type, entity_id);
CREATE INDEX idx_audit_time ON audit_log (occurred_at DESC);
