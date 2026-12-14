-- Hot read paths measured against the Helios load dataset.
-- The partial movement index matches queries that name CHECK_IN and CHECK_OUT as literals.
-- A bind parameter IN list does not imply the partial predicate, so those queries use literals.

CREATE INDEX idx_gate_event_movement
    ON gate_event (site_id, person_id, occurred_at DESC, id DESC)
    WHERE event_type IN ('CHECK_IN', 'CHECK_OUT');

-- Covering replacement for the daily gate-activity aggregate.
DROP INDEX idx_gate_event_site_time;

CREATE INDEX idx_gate_event_site_time
    ON gate_event (site_id, occurred_at)
    INCLUDE (event_type, gate_name, denial_reason);

-- Expiring approved permits at one site. The expiry job still uses idx_permit_status_until.
CREATE INDEX idx_permit_site_status_until
    ON permit (site_id, status, valid_until);

ANALYZE gate_event;
ANALYZE permit;
ANALYZE watchlist_entry;
