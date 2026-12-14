package dev.fridman.siteaccess.load;

import java.util.List;

/**
 * Fixed layout for the fictional Helios campus load dataset.
 *
 * <p>Every row is a pure function of the permit or person index and the UTC anchor date
 * supplied at runtime. There is no random generator. Layout version {@link #LAYOUT_VERSION}
 * is the only knob; changing it is a dataset change.
 */
public final class HeliosLoadPlan {

    public static final int LAYOUT_VERSION = 42;

    public static final int PEOPLE = 5_000;
    public static final int EMPLOYEES = 80;
    public static final int PERMITS = 20_000;
    public static final int READY = 3_500;
    public static final int ON_SITE = 400;
    public static final int DENY_CURRENT = 50;
    public static final int DENY_OTHER = 70;
    public static final int DENY_ENTRIES = DENY_CURRENT + DENY_OTHER;
    public static final int WATCH_ON_SITE = 30;
    public static final int WATCH_READY = 20;
    public static final int WATCH_OTHER = 200;
    public static final int WATCH_ENTRIES = WATCH_ON_SITE + WATCH_READY + WATCH_OTHER;
    public static final int HISTORY_DAYS = 183;
    public static final int TODAY_TURNAROUNDS = 1_500;
    public static final int TODAY_DENIALS = 80;
    public static final int EXPIRING_SOON = 200;

    public static final String SITE_CODE = "HFC-LOAD";
    public static final String SITE_NAME = "Helios Fabrication Campus";
    public static final String SITE_ADDRESS = "12 Industry Park, Negev";
    public static final String TIMEZONE = "Asia/Jerusalem";
    public static final String GUARD_USERNAME = "guard";
    public static final String GUARD_PASSWORD = "Demo#Access1";
    /**
     * Bcrypt (cost 10) of {@link #GUARD_PASSWORD}. Same hash as the demo migration,
     * asserted by {@code DemoPasswordHashTest}.
     */
    public static final String PASSWORD_HASH = "$2a$10$N/k17E0ba5FaMUGRBpAfmOCt0S625UxBoE0kp.R29QTDZHah4Dtdm";

    public static final String TODAY_DENIAL_REASON = "WATCHLIST_DENY";

    private static final String[] DENIAL_REASONS = {"PERMIT_NOT_ACTIVE", "TRAINING_INVALID", "WATCHLIST_DENY"};
    private static final String[] GATES = {"Gate A", "Gate B", "Gate C"};
    private static final String[] CONTRACTORS = {
        "Cedar Calibration",
        "Blue Yarrow Facilities",
        "North Glass Contractors",
        "Paper Birch Logistics"
    };

    public record ZoneSpec(String code, String name, String sensitivity, boolean escortRequired) {
    }

    public static final List<ZoneSpec> ZONES = List.of(
            new ZoneSpec("LOBBY", "Main Lobby", "PUBLIC", false),
            new ZoneSpec("YARD", "Yard", "PUBLIC", false),
            new ZoneSpec("DOCK", "Loading Dock", "CONTROLLED", false),
            new ZoneSpec("PRODUCTION", "Production Floor", "CONTROLLED", false),
            new ZoneSpec("CLEANROOM", "Clean Room", "RESTRICTED", true),
            new ZoneSpec("DATA_HALL", "Data Hall", "CRITICAL", true));

    private HeliosLoadPlan() {
    }

    public static int visitors() {
        return PEOPLE - EMPLOYEES;
    }

    public static int currentPermits() {
        return READY + ON_SITE + DENY_CURRENT;
    }

    public static int historicalStart() {
        return currentPermits();
    }

    public static int historicalPermits() {
        return PERMITS - currentPermits();
    }

    public static int firstVisitorId() {
        return EMPLOYEES + 1;
    }

    public static String reference(int permitIndex) {
        return String.format("PRM-L%05d", permitIndex + 1);
    }

    /** Work-zone position in {@link #ZONES}, skipping the lobby at index 0. Range 1..5. */
    public static int workZoneOrdinal(int permitIndex) {
        return 1 + (Math.floorMod(permitIndex, 5));
    }

    public static ZoneSpec workZone(int permitIndex) {
        return ZONES.get(workZoneOrdinal(permitIndex));
    }

    public static boolean needsRestrictedTraining(int permitIndex) {
        String sensitivity = workZone(permitIndex).sensitivity();
        return "RESTRICTED".equals(sensitivity) || "CRITICAL".equals(sensitivity);
    }

    public static int hostPersonId(int permitIndex) {
        return 4 + Math.floorMod(permitIndex, 77);
    }

    public static int subjectId(int permitIndex) {
        if (permitIndex < currentPermits()) {
            return firstVisitorId() + permitIndex;
        }
        return firstVisitorId() + Math.floorMod(permitIndex, visitors());
    }

    public static String historicalStatus(int permitIndex) {
        int bucket = Math.floorMod(permitIndex - historicalStart(), 20);
        if (bucket == 0) {
            return "REJECTED";
        }
        if (bucket == 1) {
            return "REVOKED";
        }
        return "EXPIRED";
    }

    /** Days before the anchor date. 1 is yesterday, {@link #HISTORY_DAYS} is the oldest day. */
    public static int historyDayOffset(int permitIndex) {
        int n = permitIndex - historicalStart();
        return 1 + Math.floorMod(n, HISTORY_DAYS);
    }

    public static String gateName(int permitIndex) {
        return GATES[Math.floorMod(permitIndex, GATES.length)];
    }

    public static String historicalDenialReason(int permitIndex) {
        return DENIAL_REASONS[Math.floorMod(permitIndex, DENIAL_REASONS.length)];
    }

    public static String company(int personId) {
        if (personId <= EMPLOYEES) {
            return "Helios Fabrication";
        }
        return CONTRACTORS[Math.floorMod(personId, CONTRACTORS.length)];
    }

    public static String personType(int personId) {
        if (personId <= EMPLOYEES) {
            return "EMPLOYEE";
        }
        return personId % 2 == 0 ? "CONTRACTOR" : "VISITOR";
    }

    public static String fullName(int personId) {
        if (personId <= EMPLOYEES) {
            return String.format("Helios Employee %04d", personId);
        }
        return String.format("Helios Visitor %04d", personId);
    }

    public static int expectedGateEvents() {
        int events = 0;
        for (int i = historicalStart(); i < PERMITS; i++) {
            events += "REJECTED".equals(historicalStatus(i)) ? 1 : 2;
        }
        events += TODAY_TURNAROUNDS * 2;
        events += ON_SITE;
        events += TODAY_DENIALS;
        return events;
    }

    public static int expectedTrainingRows() {
        int rows = 0;
        for (int i = 0; i < currentPermits(); i++) {
            rows++;
            if (needsRestrictedTraining(i)) {
                rows++;
            }
        }
        return rows;
    }

    public static boolean readyForCheckIn(int permitIndex) {
        return permitIndex >= 0 && permitIndex < READY;
    }
}
