package dev.fridman.siteaccess.audit.archive;

import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * Shared JSON mapper for archive JSONL, manifests, and the standalone verifier.
 * Jackson 3 writes {@code Instant} values as ISO-8601 strings by default.
 */
final class AuditArchiveJson {

    static final ObjectMapper MAPPER = JsonMapper.builder().build();

    private AuditArchiveJson() {
    }
}
