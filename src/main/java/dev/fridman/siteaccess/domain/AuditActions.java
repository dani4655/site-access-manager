package dev.fridman.siteaccess.domain;

public final class AuditActions {

    public static final String PERMIT_REQUESTED = "PERMIT_REQUESTED";
    public static final String PERMIT_APPROVED = "PERMIT_APPROVED";
    public static final String PERMIT_REJECTED = "PERMIT_REJECTED";
    public static final String PERMIT_REVOKED = "PERMIT_REVOKED";
    public static final String PERMIT_EXPIRED = "PERMIT_EXPIRED";
    public static final String APPROVAL_BLOCKED = "APPROVAL_BLOCKED";
    public static final String GATE_CHECK_IN = "GATE_CHECK_IN";
    public static final String GATE_CHECK_OUT = "GATE_CHECK_OUT";
    public static final String GATE_DENIED = "GATE_DENIED";
    public static final String WATCHLIST_ADDED = "WATCHLIST_ADDED";
    public static final String WATCHLIST_DEACTIVATED = "WATCHLIST_DEACTIVATED";
    public static final String PERSON_CREATED = "PERSON_CREATED";
    public static final String TRAINING_RECORDED = "TRAINING_RECORDED";
    public static final String SITE_CREATED = "SITE_CREATED";
    public static final String ZONE_CREATED = "ZONE_CREATED";
    public static final String USER_CREATED = "USER_CREATED";
    public static final String LOGIN_LOCKED = "LOGIN_LOCKED";
    public static final String MUSTER_TRIGGERED = "MUSTER_TRIGGERED";
    public static final String MUSTER_CHECK_OFF = "MUSTER_CHECK_OFF";
    public static final String MUSTER_CLOSED = "MUSTER_CLOSED";

    public static final String PERMIT = "PERMIT";
    public static final String GATE_EVENT = "GATE_EVENT";
    public static final String WATCHLIST = "WATCHLIST";
    public static final String PERSON = "PERSON";
    public static final String SITE = "SITE";
    public static final String ZONE = "ZONE";
    public static final String USER = "USER";
    public static final String MUSTER = "MUSTER";

    private AuditActions() {
    }
}
