package dev.fridman.siteaccess.load;

import java.util.List;
import java.util.Map;

public record LoadFixture(
        int layoutVersion,
        String anchorDate,
        long siteId,
        String siteCode,
        String username,
        String password,
        List<PermitRef> permits,
        Map<String, Long> counts,
        long seedElapsedMs) {

    public record PermitRef(String reference, long zoneId) {
    }
}
