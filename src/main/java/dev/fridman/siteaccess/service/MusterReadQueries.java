package dev.fridman.siteaccess.service;

import dev.fridman.siteaccess.domain.MusterRollStatus;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.BatchPreparedStatementSetter;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Set-based reads and writes for a muster snapshot and the roll. The snapshot uses the same
 * latest-movement rule as the live roster: a person is on site when their latest
 * {@code CHECK_IN} or {@code CHECK_OUT} is a check-in. {@code DENIED} does not change presence.
 */
@Component
@RequiredArgsConstructor
public class MusterReadQueries {

    private final JdbcTemplate jdbc;

    public List<OnSitePerson> snapshotOnSite(long siteId) {
        return jdbc.query(
                """
                select person_id, full_name, person_type, occurred_at, zone_id, zone_code
                from (
                    select distinct on (e.person_id)
                           e.person_id,
                           p.full_name,
                           p.person_type,
                           e.occurred_at,
                           e.event_type,
                           e.zone_id,
                           z.code as zone_code
                    from gate_event e
                    join person p on p.id = e.person_id
                    left join zone z on z.id = e.zone_id
                    where e.site_id = ?
                      and e.event_type in ('CHECK_IN', 'CHECK_OUT')
                    order by e.person_id, e.occurred_at desc, e.id desc
                ) latest
                where event_type = 'CHECK_IN'
                order by person_id
                """,
                (rs, rowNum) -> new OnSitePerson(
                        rs.getLong("person_id"),
                        rs.getString("full_name"),
                        rs.getString("person_type"),
                        readInstant(rs.getObject("occurred_at")),
                        (Long) rs.getObject("zone_id"),
                        rs.getString("zone_code")),
                siteId);
    }

    public OnSitePerson currentVisit(long siteId, long personId) {
        List<OnSitePerson> rows = jdbc.query(
                """
                select person_id, full_name, person_type, occurred_at, zone_id, zone_code
                from (
                    select distinct on (e.person_id)
                           e.person_id,
                           p.full_name,
                           p.person_type,
                           e.occurred_at,
                           e.event_type,
                           e.zone_id,
                           z.code as zone_code
                    from gate_event e
                    join person p on p.id = e.person_id
                    left join zone z on z.id = e.zone_id
                    where e.site_id = ?
                      and e.person_id = ?
                      and e.event_type in ('CHECK_IN', 'CHECK_OUT')
                    order by e.person_id, e.occurred_at desc, e.id desc
                ) latest
                where event_type = 'CHECK_IN'
                """,
                (rs, rowNum) -> new OnSitePerson(
                        rs.getLong("person_id"),
                        rs.getString("full_name"),
                        rs.getString("person_type"),
                        readInstant(rs.getObject("occurred_at")),
                        (Long) rs.getObject("zone_id"),
                        rs.getString("zone_code")),
                siteId,
                personId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    public Long insertActive(long siteId, String reason, long triggeredById, Instant triggeredAt) {
        List<Long> ids = jdbc.query(
                """
                insert into muster_event (
                    site_id, reason, status, triggered_by_id, triggered_at, total_headcount, version)
                values (?, ?, 'ACTIVE', ?, ?, 0, 0)
                on conflict (site_id) where status = 'ACTIVE' do nothing
                returning id
                """,
                (rs, rowNum) -> rs.getLong("id"),
                siteId,
                reason,
                triggeredById,
                OffsetDateTime.ofInstant(triggeredAt, ZoneOffset.UTC));
        return ids.isEmpty() ? null : ids.get(0);
    }

    public void insertSnapshot(long musterId, List<OnSitePerson> people) {
        if (people.isEmpty()) {
            return;
        }
        jdbc.batchUpdate(
                """
                insert into muster_roll_entry (
                    muster_id, person_id, last_known_zone_id, checked_in_at, status, late_discovered, version)
                values (?, ?, ?, ?, 'MISSING', false, 0)
                """,
                new BatchPreparedStatementSetter() {
                    @Override
                    public void setValues(PreparedStatement ps, int i) throws SQLException {
                        OnSitePerson person = people.get(i);
                        ps.setLong(1, musterId);
                        ps.setLong(2, person.personId());
                        if (person.zoneId() == null) {
                            ps.setObject(3, null);
                        } else {
                            ps.setLong(3, person.zoneId());
                        }
                        ps.setObject(4, person.checkedInAt() == null
                                ? null
                                : OffsetDateTime.ofInstant(person.checkedInAt(), ZoneOffset.UTC));
                    }

                    @Override
                    public int getBatchSize() {
                        return people.size();
                    }
                });
    }

    public List<RollRow> roll(long musterId, MusterRollStatus status, String zoneCode) {
        StringBuilder sql = new StringBuilder("""
                select e.id, e.person_id, p.full_name, p.person_type, e.last_known_zone_id, z.code as zone_code,
                       e.checked_in_at, e.status, e.muster_point, e.accounted_by_id, u.username as accounted_by,
                       e.accounted_at, e.notes, e.late_discovered, e.version
                from muster_roll_entry e
                join person p on p.id = e.person_id
                left join zone z on z.id = e.last_known_zone_id
                left join app_user u on u.id = e.accounted_by_id
                where e.muster_id = ?
                """);
        List<Object> args = new ArrayList<>();
        args.add(musterId);
        if (status != null) {
            sql.append(" and e.status = ?");
            args.add(status.name());
        }
        if (zoneCode != null) {
            sql.append(" and z.code = ?");
            args.add(zoneCode);
        }
        sql.append(" order by p.full_name, e.person_id");
        return jdbc.query(sql.toString(), (rs, rowNum) -> mapRoll(rs), args.toArray());
    }

    public RollCounts counts(long musterId) {
        return jdbc.queryForObject(
                """
                select count(*) as total,
                       count(*) filter (where status = 'ACCOUNTED_FOR') as accounted,
                       count(*) filter (where status = 'MISSING') as missing,
                       count(*) filter (where status = 'ASSISTANCE_NEEDED') as assistance
                from muster_roll_entry
                where muster_id = ?
                """,
                (rs, rowNum) -> new RollCounts(
                        rs.getLong("total"),
                        rs.getLong("accounted"),
                        rs.getLong("missing"),
                        rs.getLong("assistance")),
                musterId);
    }

    public List<ZoneBreakdown> byZone(long musterId) {
        return jdbc.query(
                """
                select coalesce(z.code, 'UNKNOWN') as zone_code,
                       count(*) as total,
                       count(*) filter (where e.status = 'ACCOUNTED_FOR') as accounted,
                       count(*) filter (where e.status = 'MISSING') as missing,
                       count(*) filter (where e.status = 'ASSISTANCE_NEEDED') as assistance
                from muster_roll_entry e
                left join zone z on z.id = e.last_known_zone_id
                where e.muster_id = ?
                group by coalesce(z.code, 'UNKNOWN')
                order by zone_code
                """,
                (rs, rowNum) -> new ZoneBreakdown(
                        rs.getString("zone_code"),
                        rs.getLong("total"),
                        rs.getLong("accounted"),
                        rs.getLong("missing"),
                        rs.getLong("assistance")),
                musterId);
    }

    public long assistanceEvents(long musterId) {
        Long count = jdbc.queryForObject(
                """
                select count(*)
                from audit_log
                where action = 'MUSTER_CHECK_OFF'
                  and entity_type = 'MUSTER'
                  and entity_id = ?
                  and detail like '%status=ASSISTANCE_NEEDED%'
                """,
                Long.class,
                Long.toString(musterId));
        return count == null ? 0 : count;
    }

    private static RollRow mapRoll(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new RollRow(
                rs.getLong("id"),
                rs.getLong("person_id"),
                rs.getString("full_name"),
                rs.getString("person_type"),
                (Long) rs.getObject("last_known_zone_id"),
                rs.getString("zone_code"),
                readInstant(rs.getObject("checked_in_at")),
                rs.getString("status"),
                rs.getString("muster_point"),
                (Long) rs.getObject("accounted_by_id"),
                rs.getString("accounted_by"),
                readInstant(rs.getObject("accounted_at")),
                rs.getString("notes"),
                rs.getBoolean("late_discovered"),
                rs.getLong("version"));
    }

    private static Instant readInstant(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof OffsetDateTime offset) {
            return offset.toInstant();
        }
        if (value instanceof Timestamp timestamp) {
            return timestamp.toInstant();
        }
        if (value instanceof Instant instant) {
            return instant;
        }
        throw new IllegalStateException("Unsupported timestamp type " + value.getClass().getName());
    }

    public record OnSitePerson(
            long personId,
            String fullName,
            String personType,
            Instant checkedInAt,
            Long zoneId,
            String zoneCode) {
    }

    public record RollRow(
            long id,
            long personId,
            String fullName,
            String personType,
            Long zoneId,
            String zoneCode,
            Instant checkedInAt,
            String status,
            String musterPoint,
            Long accountedById,
            String accountedBy,
            Instant accountedAt,
            String notes,
            boolean lateDiscovered,
            long version) {
    }

    public record RollCounts(long total, long accounted, long missing, long assistanceNeeded) {
    }

    public record ZoneBreakdown(String zoneCode, long total, long accounted, long missing, long assistanceNeeded) {
    }
}
