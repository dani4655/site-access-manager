package dev.fridman.siteaccess.load;

import dev.fridman.siteaccess.load.HeliosLoadPlan.ZoneSpec;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.BatchPreparedStatementSetter;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Inserts the Helios load dataset with JDBC batches. The profile is opt-in so tests and the demo stay small.
 */
@Service
@Profile("load")
@RequiredArgsConstructor
public class HeliosLoadSeeder {

    private static final int BATCH = 500;

    private final JdbcTemplate jdbc;
    private final Clock clock;

    public boolean isLoaded() {
        Integer existing = jdbc.queryForObject(
                "select count(*) from site where code = ?", Integer.class, HeliosLoadPlan.SITE_CODE);
        if (existing != null && existing > 0) {
            return true;
        }
        Integer any = jdbc.queryForObject("select count(*) from site", Integer.class);
        if (any != null && any > 0) {
            throw new IllegalStateException(
                    "The load profile expects an empty database or an existing " + HeliosLoadPlan.SITE_CODE + " site");
        }
        return false;
    }

    @Transactional
    public LoadFixture seed() {
        LocalDate anchor = LocalDate.now(clock.withZone(ZoneOffset.UTC));
        Instant createdAt = anchor.atStartOfDay().toInstant(ZoneOffset.UTC);
        long started = System.nanoTime();

        long siteId = insertSite(createdAt);
        Map<String, Long> zoneIds = insertZones(siteId, createdAt);
        insertPeople(createdAt);
        insertUsers(createdAt);
        long guardId = requireUser("guard");
        long managerId = requireUser("manager");
        insertTraining(anchor, createdAt);
        insertPermits(siteId, managerId, anchor, createdAt);
        assertSerialRange("person", HeliosLoadPlan.PEOPLE);
        assertSerialRange("permit", HeliosLoadPlan.PERMITS);
        insertPermitZones(zoneIds);
        insertWatchlist(siteId, managerId, anchor, createdAt);
        int events = insertGateEvents(siteId, guardId, zoneIds, anchor);
        jdbc.execute("ANALYZE");

        Map<String, Long> counts = countRows();
        counts.put("gateEventsInserted", (long) events);
        if (events != HeliosLoadPlan.expectedGateEvents()) {
            throw new IllegalStateException("gate events " + events + " != " + HeliosLoadPlan.expectedGateEvents());
        }
        requireCount("person", HeliosLoadPlan.PEOPLE);
        requireCount("permit", HeliosLoadPlan.PERMITS);
        requireCount("permit_zone", HeliosLoadPlan.PERMITS * 2L);
        requireCount("safety_training", HeliosLoadPlan.expectedTrainingRows());
        requireCount("watchlist_entry", HeliosLoadPlan.DENY_ENTRIES + HeliosLoadPlan.WATCH_ENTRIES);

        List<LoadFixture.PermitRef> pool = new ArrayList<>(HeliosLoadPlan.READY);
        for (int i = 0; i < HeliosLoadPlan.READY; i++) {
            pool.add(new LoadFixture.PermitRef(
                    HeliosLoadPlan.reference(i), zoneIds.get(HeliosLoadPlan.workZone(i).code())));
        }
        long elapsedMs = (System.nanoTime() - started) / 1_000_000L;
        return new LoadFixture(
                HeliosLoadPlan.LAYOUT_VERSION,
                anchor.toString(),
                siteId,
                HeliosLoadPlan.SITE_CODE,
                HeliosLoadPlan.GUARD_USERNAME,
                HeliosLoadPlan.GUARD_PASSWORD,
                pool,
                counts,
                elapsedMs);
    }

    private long insertSite(Instant createdAt) {
        jdbc.update(
                """
                insert into site (code, name, address, timezone, created_at)
                values (?, ?, ?, ?, ?)
                """,
                HeliosLoadPlan.SITE_CODE,
                HeliosLoadPlan.SITE_NAME,
                HeliosLoadPlan.SITE_ADDRESS,
                HeliosLoadPlan.TIMEZONE,
                OffsetDateTime.ofInstant(createdAt, ZoneOffset.UTC));
        Long id = jdbc.queryForObject("select id from site where code = ?", Long.class, HeliosLoadPlan.SITE_CODE);
        if (id == null) {
            throw new IllegalStateException("site insert did not return an id");
        }
        return id;
    }

    private Map<String, Long> insertZones(long siteId, Instant createdAt) {
        for (ZoneSpec zone : HeliosLoadPlan.ZONES) {
            jdbc.update(
                    """
                    insert into zone (site_id, code, name, sensitivity, escort_required, created_at)
                    values (?, ?, ?, ?, ?, ?)
                    """,
                    siteId,
                    zone.code(),
                    zone.name(),
                    zone.sensitivity(),
                    zone.escortRequired(),
                    OffsetDateTime.ofInstant(createdAt, ZoneOffset.UTC));
        }
        Map<String, Long> ids = new LinkedHashMap<>();
        jdbc.query(
                "select id, code from zone where site_id = ? order by id",
                rs -> {
                    ids.put(rs.getString("code"), rs.getLong("id"));
                },
                siteId);
        if (ids.size() != HeliosLoadPlan.ZONES.size()) {
            throw new IllegalStateException("expected " + HeliosLoadPlan.ZONES.size() + " zones, found " + ids.size());
        }
        return ids;
    }

    private void insertPeople(Instant createdAt) {
        batch(
                """
                insert into person (
                    person_type, full_name, email, phone, company, document_id,
                    employee_number, department, job_title, active, created_at)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?, true, ?)
                """,
                HeliosLoadPlan.PEOPLE,
                (ps, index) -> {
                    int personId = index + 1;
                    boolean employee = personId <= HeliosLoadPlan.EMPLOYEES;
                    ps.setString(1, HeliosLoadPlan.personType(personId));
                    ps.setString(2, HeliosLoadPlan.fullName(personId));
                    ps.setString(3, "p" + personId + "@helios-load.example");
                    ps.setNull(4, Types.VARCHAR);
                    ps.setString(5, HeliosLoadPlan.company(personId));
                    if (employee) {
                        ps.setNull(6, Types.VARCHAR);
                        ps.setString(7, String.format("E-%04d", personId));
                        ps.setString(8, "Security");
                        ps.setString(9, "Campus operations");
                    } else {
                        ps.setString(6, String.format("LD-%04d", personId));
                        ps.setNull(7, Types.VARCHAR);
                        ps.setNull(8, Types.VARCHAR);
                        ps.setNull(9, Types.VARCHAR);
                    }
                    setInstant(ps, 10, createdAt);
                });
    }

    private void insertUsers(Instant createdAt) {
        insertUser("admin", "ADMIN", null, createdAt);
        insertUser("manager", "SECURITY_MANAGER", 1L, createdAt);
        insertUser("guard", "GUARD", 2L, createdAt);
        insertUser("host", "HOST_EMPLOYEE", 3L, createdAt);
    }

    private void insertUser(String username, String role, Long personId, Instant createdAt) {
        jdbc.update(
                """
                insert into app_user (username, password_hash, role, person_id, enabled, created_at)
                values (?, ?, ?, ?, true, ?)
                """,
                (PreparedStatement ps) -> {
                    ps.setString(1, username);
                    ps.setString(2, HeliosLoadPlan.PASSWORD_HASH);
                    ps.setString(3, role);
                    if (personId == null) {
                        ps.setNull(4, Types.BIGINT);
                    } else {
                        ps.setLong(4, personId);
                    }
                    setInstant(ps, 5, createdAt);
                });
    }

    private long requireUser(String username) {
        Long id = jdbc.queryForObject("select id from app_user where username = ?", Long.class, username);
        if (id == null) {
            throw new IllegalStateException("missing user " + username);
        }
        return id;
    }

    private void insertTraining(LocalDate anchor, Instant createdAt) {
        LocalDate completed = anchor.minusDays(40);
        LocalDate validUntil = anchor.plusDays(400);
        List<TrainingRow> rows = new ArrayList<>(HeliosLoadPlan.expectedTrainingRows());
        for (int i = 0; i < HeliosLoadPlan.currentPermits(); i++) {
            long personId = HeliosLoadPlan.subjectId(i);
            rows.add(new TrainingRow(personId, "SITE_INDUCTION", "IND-" + personId));
            if (HeliosLoadPlan.needsRestrictedTraining(i)) {
                rows.add(new TrainingRow(personId, "RESTRICTED_AREA", "RST-" + personId));
            }
        }
        flushTraining(rows, completed, validUntil, createdAt);
    }

    private void flushTraining(List<TrainingRow> rows, LocalDate completed, LocalDate validUntil, Instant createdAt) {
        batchList(
                """
                insert into safety_training (person_id, training_code, completed_on, valid_until, certificate_ref, created_at)
                values (?, ?, ?, ?, ?, ?)
                """,
                rows,
                (ps, row) -> {
                    ps.setLong(1, row.personId);
                    ps.setString(2, row.code);
                    ps.setObject(3, completed);
                    ps.setObject(4, validUntil);
                    ps.setString(5, row.certificate);
                    setInstant(ps, 6, createdAt);
                });
    }

    private void insertPermits(long siteId, long managerId, LocalDate anchor, Instant createdAt) {
        Instant currentFrom = anchor.atStartOfDay().toInstant(ZoneOffset.UTC).minusSeconds(2 * 3600);
        Instant soonUntil = anchor.plusDays(1).atTime(LocalTime.of(18, 0)).toInstant(ZoneOffset.UTC);
        Instant laterUntil = anchor.plusDays(7).atTime(LocalTime.of(18, 0)).toInstant(ZoneOffset.UTC);
        batch(
                """
                insert into permit (
                    reference, site_id, subject_id, host_id, purpose, status,
                    valid_from, valid_until, requested_by_id, decided_by_id, decided_at,
                    decision_note, created_at, version)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0)
                """,
                HeliosLoadPlan.PERMITS,
                (ps, index) -> bindPermit(ps, index, siteId, managerId, anchor, createdAt, currentFrom, soonUntil, laterUntil));
    }

    private void bindPermit(
            PreparedStatement ps,
            int index,
            long siteId,
            long managerId,
            LocalDate anchor,
            Instant createdAt,
            Instant currentFrom,
            Instant soonUntil,
            Instant laterUntil) throws SQLException {
        boolean current = index < HeliosLoadPlan.currentPermits();
        String status = current ? "APPROVED" : HeliosLoadPlan.historicalStatus(index);
        Instant from;
        Instant until;
        if (current) {
            from = currentFrom;
            until = index < HeliosLoadPlan.EXPIRING_SOON ? soonUntil : laterUntil;
        } else {
            LocalDate day = anchor.minusDays(HeliosLoadPlan.historyDayOffset(index));
            from = day.atTime(7, 0).toInstant(ZoneOffset.UTC);
            until = day.atTime(18, 0).toInstant(ZoneOffset.UTC);
        }
        ps.setString(1, HeliosLoadPlan.reference(index));
        ps.setLong(2, siteId);
        ps.setLong(3, HeliosLoadPlan.subjectId(index));
        ps.setLong(4, HeliosLoadPlan.hostPersonId(index));
        ps.setString(5, "Scheduled access at Helios Fabrication Campus");
        ps.setString(6, status);
        setInstant(ps, 7, from);
        setInstant(ps, 8, until);
        ps.setLong(9, managerId);
        ps.setLong(10, managerId);
        setInstant(ps, 11, from);
        ps.setString(12, "seeded");
        setInstant(ps, 13, createdAt);
    }

    private void insertPermitZones(Map<String, Long> zoneIds) {
        Long lobbyId = zoneIds.get("LOBBY");
        List<ZoneLink> links = new ArrayList<>(HeliosLoadPlan.PERMITS * 2);
        for (int i = 0; i < HeliosLoadPlan.PERMITS; i++) {
            long permitId = i + 1L;
            links.add(new ZoneLink(permitId, lobbyId));
            links.add(new ZoneLink(permitId, zoneIds.get(HeliosLoadPlan.workZone(i).code())));
        }
        batchList(
                "insert into permit_zone (permit_id, zone_id) values (?, ?)",
                links,
                (ps, link) -> {
                    ps.setLong(1, link.permitId);
                    ps.setLong(2, link.zoneId);
                });
    }

    private void insertWatchlist(long siteId, long managerId, LocalDate anchor, Instant createdAt) {
        Instant activeFrom = anchor.minusDays(10).atStartOfDay().toInstant(ZoneOffset.UTC);
        List<WatchRow> rows = new ArrayList<>(HeliosLoadPlan.DENY_ENTRIES + HeliosLoadPlan.WATCH_ENTRIES);
        for (int i = 0; i < HeliosLoadPlan.DENY_CURRENT; i++) {
            int permitIndex = HeliosLoadPlan.READY + HeliosLoadPlan.ON_SITE + i;
            rows.add(new WatchRow(HeliosLoadPlan.subjectId(permitIndex), "DENY", "Load-test deny: not cleared for Helios campus"));
        }
        for (int i = 0; i < HeliosLoadPlan.DENY_OTHER; i++) {
            rows.add(new WatchRow(4_300L + i, "DENY", "Load-test deny: not cleared for Helios campus"));
        }
        for (int i = 0; i < HeliosLoadPlan.WATCH_ON_SITE; i++) {
            int permitIndex = HeliosLoadPlan.READY + i;
            rows.add(new WatchRow(HeliosLoadPlan.subjectId(permitIndex), "WATCH", "Load-test watch: badge photo is old"));
        }
        for (int i = 0; i < HeliosLoadPlan.WATCH_READY; i++) {
            int permitIndex = HeliosLoadPlan.READY - HeliosLoadPlan.WATCH_READY + i;
            rows.add(new WatchRow(HeliosLoadPlan.subjectId(permitIndex), "WATCH", "Load-test watch: badge photo is old"));
        }
        for (int i = 0; i < HeliosLoadPlan.WATCH_OTHER; i++) {
            rows.add(new WatchRow(4_100L + i, "WATCH", "Load-test watch: badge photo is old"));
        }
        batchList(
                """
                insert into watchlist_entry (
                    person_id, site_id, severity, reason, active_from, active_until, active, created_by_id, created_at)
                values (?, ?, ?, ?, ?, null, true, ?, ?)
                """,
                rows,
                (ps, row) -> {
                    ps.setLong(1, row.personId);
                    ps.setLong(2, siteId);
                    ps.setString(3, row.severity);
                    ps.setString(4, row.reason);
                    setInstant(ps, 5, activeFrom);
                    ps.setLong(6, managerId);
                    setInstant(ps, 7, createdAt);
                });
    }

    private int insertGateEvents(long siteId, long guardId, Map<String, Long> zoneIds, LocalDate anchor) {
        List<EventRow> buffer = new ArrayList<>(BATCH);
        int[] count = {0};
        for (int offset = HeliosLoadPlan.HISTORY_DAYS; offset >= 1; offset--) {
            for (int index = HeliosLoadPlan.historicalStart(); index < HeliosLoadPlan.PERMITS; index++) {
                if (HeliosLoadPlan.historyDayOffset(index) != offset) {
                    continue;
                }
                LocalDate day = anchor.minusDays(offset);
                long permitId = index + 1L;
                long personId = HeliosLoadPlan.subjectId(index);
                long zoneId = zoneIds.get(HeliosLoadPlan.workZone(index).code());
                String gate = HeliosLoadPlan.gateName(index);
                if ("REJECTED".equals(HeliosLoadPlan.historicalStatus(index))) {
                    addEvent(buffer, count, siteId, guardId, personId, permitId, zoneId, "DENIED", gate,
                            day.atTime(8, 30).toInstant(ZoneOffset.UTC), HeliosLoadPlan.historicalDenialReason(index));
                } else {
                    addEvent(buffer, count, siteId, guardId, personId, permitId, zoneId, "CHECK_IN", gate,
                            day.atTime(8, 0).toInstant(ZoneOffset.UTC), null);
                    addEvent(buffer, count, siteId, guardId, personId, permitId, zoneId, "CHECK_OUT", gate,
                            day.atTime(15, 0).toInstant(ZoneOffset.UTC), null);
                }
            }
        }
        for (int index = 0; index < HeliosLoadPlan.TODAY_TURNAROUNDS; index++) {
            long permitId = index + 1L;
            long personId = HeliosLoadPlan.subjectId(index);
            long zoneId = zoneIds.get(HeliosLoadPlan.workZone(index).code());
            String gate = HeliosLoadPlan.gateName(index);
            addEvent(buffer, count, siteId, guardId, personId, permitId, zoneId, "CHECK_IN", gate,
                    anchor.atTime(6, 0).toInstant(ZoneOffset.UTC), null);
            addEvent(buffer, count, siteId, guardId, personId, permitId, zoneId, "CHECK_OUT", gate,
                    anchor.atTime(6, 30).toInstant(ZoneOffset.UTC), null);
        }
        for (int i = 0; i < HeliosLoadPlan.TODAY_DENIALS; i++) {
            int index = HeliosLoadPlan.historicalStart() + i;
            addEvent(buffer, count, siteId, guardId,
                    HeliosLoadPlan.subjectId(index),
                    index + 1L,
                    zoneIds.get(HeliosLoadPlan.workZone(index).code()),
                    "DENIED",
                    "Gate A",
                    anchor.atTime(6, 50).toInstant(ZoneOffset.UTC),
                    HeliosLoadPlan.TODAY_DENIAL_REASON);
        }
        for (int i = 0; i < HeliosLoadPlan.ON_SITE; i++) {
            int index = HeliosLoadPlan.READY + i;
            addEvent(buffer, count, siteId, guardId,
                    HeliosLoadPlan.subjectId(index),
                    index + 1L,
                    zoneIds.get(HeliosLoadPlan.workZone(index).code()),
                    "CHECK_IN",
                    HeliosLoadPlan.gateName(index),
                    anchor.atTime(6, 45).toInstant(ZoneOffset.UTC),
                    null);
        }
        flushEvents(buffer, count);
        return count[0];
    }

    private void addEvent(
            List<EventRow> buffer,
            int[] count,
            long siteId,
            long guardId,
            long personId,
            long permitId,
            long zoneId,
            String type,
            String gate,
            Instant at,
            String denial) {
        buffer.add(new EventRow(siteId, personId, permitId, zoneId, type, gate, at, guardId, denial));
        if (buffer.size() >= BATCH) {
            flushEvents(buffer, count);
        }
    }

    private void flushEvents(List<EventRow> buffer, int[] count) {
        if (buffer.isEmpty()) {
            return;
        }
        batchList(
                """
                insert into gate_event (
                    site_id, person_id, permit_id, zone_id, event_type, gate_name,
                    occurred_at, recorded_by_id, note, denial_reason)
                values (?, ?, ?, ?, ?, ?, ?, ?, null, ?)
                """,
                buffer,
                (ps, row) -> {
                    ps.setLong(1, row.siteId);
                    ps.setLong(2, row.personId);
                    ps.setLong(3, row.permitId);
                    ps.setLong(4, row.zoneId);
                    ps.setString(5, row.type);
                    ps.setString(6, row.gate);
                    setInstant(ps, 7, row.at);
                    ps.setLong(8, row.guardId);
                    if (row.denial == null) {
                        ps.setNull(9, Types.VARCHAR);
                    } else {
                        ps.setString(9, row.denial);
                    }
                });
        count[0] += buffer.size();
        buffer.clear();
    }

    private void assertSerialRange(String table, int expected) {
        Map<String, Object> row = jdbc.queryForMap("select count(*) as n, min(id) as lo, max(id) as hi from " + table);
        long n = ((Number) row.get("n")).longValue();
        long lo = ((Number) row.get("lo")).longValue();
        long hi = ((Number) row.get("hi")).longValue();
        if (n != expected || lo != 1 || hi != expected) {
            throw new IllegalStateException(table + " ids are not 1.." + expected + " (count=" + n + " min=" + lo + " max=" + hi + ")");
        }
    }

    private void requireCount(String table, long expected) {
        Long actual = jdbc.queryForObject("select count(*) from " + table, Long.class);
        if (actual == null || actual != expected) {
            throw new IllegalStateException(table + " count " + actual + " != " + expected);
        }
    }

    private Map<String, Long> countRows() {
        Map<String, Long> counts = new LinkedHashMap<>();
        counts.put("people", queryCount("person"));
        counts.put("permits", queryCount("permit"));
        counts.put("gateEvents", queryCount("gate_event"));
        counts.put("deny", jdbc.queryForObject(
                "select count(*) from watchlist_entry where severity = 'DENY'", Long.class));
        counts.put("watch", jdbc.queryForObject(
                "select count(*) from watchlist_entry where severity = 'WATCH'", Long.class));
        counts.put("readyPool", (long) HeliosLoadPlan.READY);
        return counts;
    }

    private long queryCount(String table) {
        Long value = jdbc.queryForObject("select count(*) from " + table, Long.class);
        return value == null ? 0 : value;
    }

    private void batch(String sql, int total, RowBinder binder) {
        for (int start = 0; start < total; start += BATCH) {
            int count = Math.min(BATCH, total - start);
            int from = start;
            jdbc.batchUpdate(sql, new BatchPreparedStatementSetter() {
                @Override
                public void setValues(PreparedStatement ps, int i) throws SQLException {
                    binder.bind(ps, from + i);
                }

                @Override
                public int getBatchSize() {
                    return count;
                }
            });
        }
    }

    private <T> void batchList(String sql, List<T> rows, RowListBinder<T> binder) {
        for (int start = 0; start < rows.size(); start += BATCH) {
            int count = Math.min(BATCH, rows.size() - start);
            int from = start;
            jdbc.batchUpdate(sql, new BatchPreparedStatementSetter() {
                @Override
                public void setValues(PreparedStatement ps, int i) throws SQLException {
                    binder.bind(ps, rows.get(from + i));
                }

                @Override
                public int getBatchSize() {
                    return count;
                }
            });
        }
    }

    private static void setInstant(PreparedStatement ps, int index, Instant value) throws SQLException {
        ps.setObject(index, OffsetDateTime.ofInstant(value, ZoneOffset.UTC));
    }

    @FunctionalInterface
    private interface RowBinder {
        void bind(PreparedStatement ps, int index) throws SQLException;
    }

    @FunctionalInterface
    private interface RowListBinder<T> {
        void bind(PreparedStatement ps, T row) throws SQLException;
    }

    private record TrainingRow(long personId, String code, String certificate) {
    }

    private record ZoneLink(long permitId, long zoneId) {
    }

    private record WatchRow(long personId, String severity, String reason) {
    }

    private record EventRow(
            long siteId,
            long personId,
            long permitId,
            long zoneId,
            String type,
            String gate,
            Instant at,
            long guardId,
            String denial) {
    }
}
