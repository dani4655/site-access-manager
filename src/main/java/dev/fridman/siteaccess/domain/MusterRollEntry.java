package dev.fridman.siteaccess.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Entity
@Table(name = "muster_roll_entry")
@Getter
@Setter
@NoArgsConstructor
public class MusterRollEntry {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "muster_id", nullable = false)
    private MusterEvent muster;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "person_id", nullable = false)
    private Person person;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "last_known_zone_id")
    private Zone lastKnownZone;

    @Column(name = "checked_in_at")
    private Instant checkedInAt;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 32)
    private MusterRollStatus status;

    @Column(name = "muster_point", length = 120)
    private String musterPoint;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "accounted_by_id")
    private UserAccount accountedBy;

    @Column(name = "accounted_at")
    private Instant accountedAt;

    @Column(name = "notes", length = 500)
    private String notes;

    @Column(name = "late_discovered", nullable = false)
    private boolean lateDiscovered;

    @Version
    @Column(name = "version", nullable = false)
    private Long version;
}
