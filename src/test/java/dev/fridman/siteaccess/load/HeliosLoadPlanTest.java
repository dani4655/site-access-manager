package dev.fridman.siteaccess.load;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class HeliosLoadPlanTest {

    @Test
    void countsMatchTheMorningRushDataset() {
        assertThat(HeliosLoadPlan.LAYOUT_VERSION).isEqualTo(42);
        assertThat(HeliosLoadPlan.PEOPLE).isEqualTo(5_000);
        assertThat(HeliosLoadPlan.PERMITS).isEqualTo(20_000);
        assertThat(HeliosLoadPlan.EMPLOYEES + HeliosLoadPlan.visitors()).isEqualTo(HeliosLoadPlan.PEOPLE);
        assertThat(HeliosLoadPlan.READY
                        + HeliosLoadPlan.ON_SITE
                        + HeliosLoadPlan.DENY_CURRENT
                        + HeliosLoadPlan.historicalPermits())
                .isEqualTo(HeliosLoadPlan.PERMITS);
        assertThat(HeliosLoadPlan.DENY_ENTRIES).isEqualTo(120);
        assertThat(HeliosLoadPlan.WATCH_ENTRIES).isEqualTo(250);
        assertThat(HeliosLoadPlan.HISTORY_DAYS).isBetween(180, 186);
        assertThat(HeliosLoadPlan.TODAY_TURNAROUNDS).isLessThanOrEqualTo(HeliosLoadPlan.READY);
        assertThat(HeliosLoadPlan.EXPIRING_SOON).isLessThanOrEqualTo(HeliosLoadPlan.READY);
        assertThat(HeliosLoadPlan.expectedGateEvents()).isGreaterThan(30_000);
    }

    @Test
    void subjectRangesDoNotOverlapAndStayInsideThePeopleTable() {
        int readyLast = HeliosLoadPlan.subjectId(HeliosLoadPlan.READY - 1);
        int onSiteFirst = HeliosLoadPlan.subjectId(HeliosLoadPlan.READY);
        assertThat(onSiteFirst).isEqualTo(readyLast + 1);

        int onSiteLast = HeliosLoadPlan.subjectId(HeliosLoadPlan.READY + HeliosLoadPlan.ON_SITE - 1);
        int denyFirst = HeliosLoadPlan.subjectId(HeliosLoadPlan.READY + HeliosLoadPlan.ON_SITE);
        assertThat(denyFirst).isEqualTo(onSiteLast + 1);

        int denyLast = HeliosLoadPlan.subjectId(HeliosLoadPlan.currentPermits() - 1);
        assertThat(denyLast).isLessThanOrEqualTo(HeliosLoadPlan.PEOPLE);
        assertThat(HeliosLoadPlan.subjectId(0)).isEqualTo(HeliosLoadPlan.firstVisitorId());
        assertThat(HeliosLoadPlan.hostPersonId(0)).isBetween(4, HeliosLoadPlan.EMPLOYEES);
        assertThat(HeliosLoadPlan.hostPersonId(10_000)).isBetween(4, HeliosLoadPlan.EMPLOYEES);
    }

    @Test
    void referencesZonesAndGateEventsArePureFunctions() {
        assertThat(HeliosLoadPlan.reference(0)).isEqualTo("PRM-L00001");
        assertThat(HeliosLoadPlan.reference(HeliosLoadPlan.READY - 1)).isEqualTo("PRM-L03500");
        assertThat(HeliosLoadPlan.reference(HeliosLoadPlan.PERMITS - 1)).isEqualTo("PRM-L20000");
        assertThat(HeliosLoadPlan.workZone(0).code()).isNotEqualTo("LOBBY");

        int restricted = 0;
        for (int i = 0; i < HeliosLoadPlan.PERMITS; i++) {
            if (HeliosLoadPlan.needsRestrictedTraining(i)) {
                restricted++;
            }
        }
        assertThat(restricted).isEqualTo(HeliosLoadPlan.PERMITS / 5 * 2);

        int events = 0;
        int rejected = 0;
        for (int i = HeliosLoadPlan.historicalStart(); i < HeliosLoadPlan.PERMITS; i++) {
            String status = HeliosLoadPlan.historicalStatus(i);
            if ("REJECTED".equals(status)) {
                rejected++;
                events += 1;
            } else {
                events += 2;
            }
            assertThat(HeliosLoadPlan.historyDayOffset(i)).isBetween(1, HeliosLoadPlan.HISTORY_DAYS);
        }
        events += HeliosLoadPlan.TODAY_TURNAROUNDS * 2;
        events += HeliosLoadPlan.ON_SITE;
        events += HeliosLoadPlan.TODAY_DENIALS;
        assertThat(rejected).isGreaterThan(0);
        assertThat(HeliosLoadPlan.expectedGateEvents()).isEqualTo(events);
        assertThat(HeliosLoadPlan.workZone(0)).isEqualTo(HeliosLoadPlan.workZone(0));
        assertThat(HeliosLoadPlan.reference(42)).isEqualTo(HeliosLoadPlan.reference(42));
    }
}
