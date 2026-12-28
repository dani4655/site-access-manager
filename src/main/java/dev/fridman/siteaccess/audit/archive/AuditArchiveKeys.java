package dev.fridman.siteaccess.audit.archive;

import java.time.LocalDate;

public final class AuditArchiveKeys {

    public static final String SEGMENT_NAME = "audit-events.jsonl.gz";
    public static final String MANIFEST_NAME = "manifest.json";

    private AuditArchiveKeys() {
    }

    public static String segmentKey(String prefix, LocalDate date) {
        return prefix + "/" + date + "/" + SEGMENT_NAME;
    }

    public static String manifestKey(String prefix, LocalDate date) {
        return prefix + "/" + date + "/" + MANIFEST_NAME;
    }
}
