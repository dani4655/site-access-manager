package dev.fridman.siteaccess.audit.archive;

public record AuditArchiveVerification(
        String status,
        String date,
        long recordCount,
        long verifiedRecordCount,
        String firstHash,
        String lastHash,
        String previousSegmentContinuity,
        Long firstBrokenSeq,
        Long firstBrokenId,
        String expectedHash,
        String actualHash,
        String reason) {

    public static final String OK = "OK";
    public static final String BROKEN = "BROKEN";
    public static final String CONTINUITY_OK = "OK";
    public static final String CONTINUITY_ABSENT = "ABSENT";
    public static final String CONTINUITY_BROKEN = "BROKEN";

    public static final String CHECKSUM_MISMATCH = "segment checksum mismatch";
    public static final String HASH_MISMATCH = "hash mismatch";
    public static final String GAP = "gap/deletion";
    public static final String MANIFEST_MISMATCH = "manifest mismatch";
    public static final String CONTINUITY_MISMATCH = "previous segment continuity mismatch";
    public static final String MISSING_OBJECT = "missing archive object";
    public static final String COUNT_MISMATCH = "record count mismatch";

    public static AuditArchiveVerification ok(
            String date,
            long recordCount,
            String firstHash,
            String lastHash,
            String previousSegmentContinuity) {
        return new AuditArchiveVerification(
                OK,
                date,
                recordCount,
                recordCount,
                firstHash,
                lastHash,
                previousSegmentContinuity,
                null,
                null,
                null,
                null,
                null);
    }

    public static AuditArchiveVerification broken(
            String date,
            long recordCount,
            long verifiedRecordCount,
            String firstHash,
            String lastHash,
            String previousSegmentContinuity,
            Long firstBrokenSeq,
            Long firstBrokenId,
            String expectedHash,
            String actualHash,
            String reason) {
        return new AuditArchiveVerification(
                BROKEN,
                date,
                recordCount,
                verifiedRecordCount,
                firstHash,
                lastHash,
                previousSegmentContinuity,
                firstBrokenSeq,
                firstBrokenId,
                expectedHash,
                actualHash,
                reason);
    }

    public boolean intact() {
        return OK.equals(status);
    }
}
