package dev.fridman.siteaccess.audit.archive;

public record AuditArchiveExportResult(String date, String outcome, long recordCount, String sha256) {

    public static final String UPLOADED = "UPLOADED";
    public static final String SKIPPED = "SKIPPED";
    public static final String LOCKED_OUT = "LOCKED_OUT";

    public static AuditArchiveExportResult uploaded(String date, long recordCount, String sha256) {
        return new AuditArchiveExportResult(date, UPLOADED, recordCount, sha256);
    }

    public static AuditArchiveExportResult skipped(String date, long recordCount, String sha256) {
        return new AuditArchiveExportResult(date, SKIPPED, recordCount, sha256);
    }

    public static AuditArchiveExportResult lockedOut(String date) {
        return new AuditArchiveExportResult(date, LOCKED_OUT, 0L, null);
    }
}
