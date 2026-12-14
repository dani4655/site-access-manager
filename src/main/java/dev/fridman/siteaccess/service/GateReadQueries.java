package dev.fridman.siteaccess.service;

import java.sql.Array;
import java.sql.Connection;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Set-based reads for the roster and the daily report. The JPQL open-visit query walked every
 * gate event and then lazy-loaded each person, which is the morning-rush N+1.
 */
@Component
@RequiredArgsConstructor
public class GateReadQueries {

    private final JdbcTemplate jdbc;

    public List<OpenVisit> openVisits(long siteId) {
        return jdbc.query(
                """
                select person_id, full_name, person_type, company, occurred_at, gate_name,
                       zone_code, permit_id, permit_reference, permit_status
                from (
                    select distinct on (e.person_id)
                           e.person_id,
                           p.full_name,
                           p.person_type,
                           p.company,
                           e.occurred_at,
                           e.gate_name,
                           e.event_type,
                           z.code as zone_code,
                           e.permit_id,
                           pm.reference as permit_reference,
                           pm.status as permit_status
                    from gate_event e
                    join person p on p.id = e.person_id
                    left join zone z on z.id = e.zone_id
                    left join permit pm on pm.id = e.permit_id
                    where e.site_id = ?
                      and e.event_type in ('CHECK_IN', 'CHECK_OUT')
                    order by e.person_id, e.occurred_at desc, e.id desc
                ) latest
                where event_type = 'CHECK_IN'
                order by occurred_at, person_id
                """,
                (rs, rowNum) -> new OpenVisit(
                        rs.getLong("person_id"),
                        rs.getString("full_name"),
                        rs.getString("person_type"),
                        rs.getString("company"),
                        rs.getObject("occurred_at", OffsetDateTime.class).toInstant(),
                        rs.getString("gate_name"),
                        rs.getString("zone_code"),
                        (Long) rs.getObject("permit_id"),
                        rs.getString("permit_reference"),
                        rs.getString("permit_status")),
                siteId);
    }

    public long openVisitCount(long siteId) {
        Long count = jdbc.queryForObject(
                """
                select count(*)
                from (
                    select distinct on (person_id) event_type
                    from gate_event
                    where site_id = ?
                      and event_type in ('CHECK_IN', 'CHECK_OUT')
                    order by person_id, occurred_at desc, id desc
                ) latest
                where event_type = 'CHECK_IN'
                """,
                Long.class,
                siteId);
        return count == null ? 0 : count;
    }

    public Map<Long, List<String>> zoneCodes(Collection<Long> permitIds) {
        if (permitIds.isEmpty()) {
            return Map.of();
        }
        Map<Long, List<String>> codes = new LinkedHashMap<>();
        jdbc.execute((ConnectionCallback<Void>) connection -> {
            try (var ps = connection.prepareStatement(
                    """
                    select pz.permit_id, z.code
                    from permit_zone pz
                    join zone z on z.id = pz.zone_id
                    where pz.permit_id = any (?)
                    order by pz.permit_id, z.code
                    """)) {
                ps.setArray(1, bigintArray(connection, permitIds));
                try (var rs = ps.executeQuery()) {
                    while (rs.next()) {
                        codes.computeIfAbsent(rs.getLong(1), key -> new ArrayList<>()).add(rs.getString(2));
                    }
                }
            }
            return null;
        });
        return codes;
    }

    public Map<Long, WatchHit> watchFlags(long siteId, Collection<Long> personIds, Instant now) {
        if (personIds.isEmpty()) {
            return Map.of();
        }
        OffsetDateTime at = OffsetDateTime.ofInstant(now, ZoneOffset.UTC);
        Map<Long, WatchHit> hits = new LinkedHashMap<>();
        jdbc.execute((ConnectionCallback<Void>) connection -> {
            try (var ps = connection.prepareStatement(
                    """
                    select person_id, severity, reason
                    from watchlist_entry
                    where active = true
                      and person_id = any (?)
                      and (site_id is null or site_id = ?)
                      and active_from <= ?
                      and (active_until is null or active_until >= ?)
                    order by person_id,
                             case when severity = 'DENY' then 0 else 1 end,
                             active_from desc,
                             id desc
                    """)) {
                ps.setArray(1, bigintArray(connection, personIds));
                ps.setLong(2, siteId);
                ps.setObject(3, at);
                ps.setObject(4, at);
                try (var rs = ps.executeQuery()) {
                    while (rs.next()) {
                        hits.putIfAbsent(rs.getLong(1), new WatchHit(rs.getString(2), rs.getString(3)));
                    }
                }
            }
            return null;
        });
        return hits;
    }

    public List<GateCount> dailyCounts(long siteId, Instant start, Instant end) {
        return jdbc.query(
                """
                select gate_name, event_type, count(*) as n
                from gate_event
                where site_id = ?
                  and occurred_at >= ?
                  and occurred_at < ?
                group by gate_name, event_type
                order by gate_name, event_type
                """,
                (rs, rowNum) -> new GateCount(rs.getString(1), rs.getString(2), rs.getLong(3)),
                siteId,
                OffsetDateTime.ofInstant(start, ZoneOffset.UTC),
                OffsetDateTime.ofInstant(end, ZoneOffset.UTC));
    }

    public List<DenialCount> denialReasons(long siteId, Instant start, Instant end) {
        return jdbc.query(
                """
                select denial_reason, count(*) as n
                from gate_event
                where site_id = ?
                  and occurred_at >= ?
                  and occurred_at < ?
                  and event_type = 'DENIED'
                  and denial_reason is not null
                group by denial_reason
                order by count(*) desc, denial_reason asc
                """,
                (rs, rowNum) -> new DenialCount(rs.getString(1), rs.getLong(2)),
                siteId,
                OffsetDateTime.ofInstant(start, ZoneOffset.UTC),
                OffsetDateTime.ofInstant(end, ZoneOffset.UTC));
    }

    private static Array bigintArray(Connection connection, Collection<Long> ids) throws java.sql.SQLException {
        return connection.createArrayOf("bigint", ids.toArray(Long[]::new));
    }

    public record OpenVisit(
            long personId,
            String fullName,
            String personType,
            String company,
            Instant checkedInAt,
            String gateName,
            String zoneCode,
            Long permitId,
            String permitReference,
            String permitStatus) {
    }

    public record WatchHit(String severity, String reason) {
    }

    public record GateCount(String gateName, String eventType, long count) {
    }

    public record DenialCount(String reason, long count) {
    }
}
