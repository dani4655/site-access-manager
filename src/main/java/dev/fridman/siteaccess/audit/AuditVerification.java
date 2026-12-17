package dev.fridman.siteaccess.audit;

public record AuditVerification(String status, long entriesChecked, Long firstBrokenSeq, String reason) {

    public static final String OK = "ok";
    public static final String BROKEN = "broken";
    public static final String HASH_MISMATCH = "hash mismatch";
    public static final String GAP = "gap/deletion";
    public static final String CHECKPOINT_MISMATCH = "checkpoint mismatch";

    public static AuditVerification ok(long entriesChecked) {
        return new AuditVerification(OK, entriesChecked, null, null);
    }

    public static AuditVerification broken(long entriesChecked, long firstBrokenSeq, String reason) {
        return new AuditVerification(BROKEN, entriesChecked, firstBrokenSeq, reason);
    }

    public boolean intact() {
        return OK.equals(status);
    }
}
