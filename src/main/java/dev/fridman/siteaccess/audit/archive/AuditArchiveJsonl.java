package dev.fridman.siteaccess.audit.archive;

import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.fridman.siteaccess.audit.AuditCanonicalSerializer;
import dev.fridman.siteaccess.audit.AuditHasher;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.temporal.ChronoField;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * Gzipped JSONL for one UTC day. Each line is one audit row. The SHA-256 in the manifest is
 * over the gzipped bytes, not the uncompressed text.
 */
public final class AuditArchiveJsonl {

    private static final ObjectMapper JSON = new ObjectMapper();

    private static final DateTimeFormatter OCCURRED_AT = new DateTimeFormatterBuilder()
            .appendPattern("yyyy-MM-dd'T'HH:mm:ss")
            .appendFraction(ChronoField.NANO_OF_SECOND, 6, 6, true)
            .appendLiteral('Z')
            .toFormatter(Locale.ROOT)
            .withZone(ZoneOffset.UTC);

    private AuditArchiveJsonl() {
    }

    public static byte[] gzip(List<AuditArchiveEntry> entries) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (GZIPOutputStream gzip = new GZIPOutputStream(bytes)) {
            for (AuditArchiveEntry entry : entries) {
                gzip.write(line(entry).getBytes(StandardCharsets.UTF_8));
                gzip.write('\n');
            }
        } catch (IOException exception) {
            throw new IllegalStateException("Could not gzip the audit JSONL segment", exception);
        }
        return bytes.toByteArray();
    }

    public static List<AuditArchiveEntry> readGzip(byte[] gzipped) {
        try (GZIPInputStream gzip = new GZIPInputStream(new ByteArrayInputStream(gzipped))) {
            String text = new String(gzip.readAllBytes(), StandardCharsets.UTF_8);
            return parse(text);
        } catch (IOException exception) {
            throw new IllegalArgumentException("Audit segment is not valid gzip JSONL", exception);
        }
    }

    public static String sha256(byte[] gzipped) {
        return AuditHasher.sha256Hex(gzipped);
    }

    static List<AuditArchiveEntry> parse(String text) {
        List<AuditArchiveEntry> entries = new ArrayList<>();
        if (text == null || text.isEmpty()) {
            return entries;
        }
        String[] lines = text.split("\n", -1);
        for (String line : lines) {
            if (line.isBlank()) {
                continue;
            }
            entries.add(readLine(line));
        }
        return entries;
    }

    private static String line(AuditArchiveEntry entry) {
        try {
            return JSON.writeValueAsString(new JsonlRow(
                    entry.id(),
                    entry.seq(),
                    OCCURRED_AT.format(AuditCanonicalSerializer.micros(entry.occurredAt())),
                    entry.actorId(),
                    entry.action(),
                    entry.entityType(),
                    entry.entityId(),
                    entry.siteId(),
                    entry.detail(),
                    entry.prevHash(),
                    entry.entryHash()));
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Could not serialize audit seq " + entry.seq(), exception);
        }
    }

    private static AuditArchiveEntry readLine(String line) {
        try {
            JsonlRow row = JSON.readValue(line, JsonlRow.class);
            return new AuditArchiveEntry(
                    row.id(),
                    row.seq(),
                    Instant.parse(row.occurredAt()),
                    row.actorId(),
                    row.action(),
                    row.entityType(),
                    row.entityId(),
                    row.siteId(),
                    row.detail(),
                    row.prevHash(),
                    row.entryHash());
        } catch (JsonProcessingException exception) {
            throw new IllegalArgumentException("Audit JSONL line is not valid JSON", exception);
        }
    }

    @JsonPropertyOrder({
        "id",
        "seq",
        "occurredAt",
        "actorId",
        "action",
        "entityType",
        "entityId",
        "siteId",
        "detail",
        "prevHash",
        "entryHash"
    })
    private record JsonlRow(
            long id,
            long seq,
            String occurredAt,
            Long actorId,
            String action,
            String entityType,
            String entityId,
            Long siteId,
            String detail,
            String prevHash,
            String entryHash) {
    }
}
