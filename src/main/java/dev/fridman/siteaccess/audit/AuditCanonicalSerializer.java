package dev.fridman.siteaccess.audit;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.temporal.ChronoField;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import org.springframework.stereotype.Component;

/**
 * Canonical bytes for an audit entry and for a signed checkpoint.
 *
 * <p>The entry is one JSON object with keys in code-point order, no insignificant whitespace,
 * and UTF-8. Timestamps are UTC with exactly six fractional digits, which is the precision
 * PostgreSQL stores. A {@code detail} value that is a JSON object or array is re-serialized
 * with sorted keys, so key order in the stored text does not change the hash. Any other detail
 * is a JSON string. The first entry uses {@link #GENESIS_PREV_HASH}.
 */
@Component
public class AuditCanonicalSerializer {

    public static final String GENESIS_PREV_HASH =
            "0000000000000000000000000000000000000000000000000000000000000000";

    private static final ObjectMapper JSON = new ObjectMapper();

    private static final DateTimeFormatter OCCURRED_AT = new DateTimeFormatterBuilder()
            .appendPattern("yyyy-MM-dd'T'HH:mm:ss")
            .appendFraction(ChronoField.NANO_OF_SECOND, 6, 6, true)
            .appendLiteral('Z')
            .toFormatter(Locale.ROOT)
            .withZone(ZoneOffset.UTC);

    public static Instant micros(Instant instant) {
        return instant.truncatedTo(ChronoUnit.MICROS);
    }

    public String serialize(AuditChainRecord record) {
        StringBuilder body = new StringBuilder(256);
        body.append('{');
        appendField(body, true, "action", jsonString(record.action()));
        appendField(body, false, "actor", record.actorId() == null ? "null" : Long.toString(record.actorId()));
        appendField(body, false, "detail", canonicalDetail(record.detail()));
        appendField(body, false, "entityId", record.entityId() == null ? "null" : jsonString(record.entityId()));
        appendField(body, false, "entityType", jsonString(record.entityType()));
        appendField(body, false, "occurredAt", jsonString(OCCURRED_AT.format(micros(record.occurredAt()))));
        appendField(body, false, "prevHash", jsonString(record.prevHash()));
        appendField(body, false, "seq", Long.toString(record.seq()));
        body.append('}');
        return body.toString();
    }

    public String entryHash(AuditChainRecord record) {
        return AuditHasher.sha256Hex(serialize(record));
    }

    public String checkpointPayload(long headSeq, String headHash) {
        return "{\"headHash\":" + jsonString(headHash) + ",\"headSeq\":" + headSeq + "}";
    }

    public String checkpointSignature(String hmacKey, long headSeq, String headHash) {
        return AuditHasher.hmacSha256Hex(hmacKey, checkpointPayload(headSeq, headHash));
    }

    /**
     * Objects and arrays are canonical JSON. Everything else, including plain text, is a JSON string.
     * {@code null} is JSON null.
     */
    public String canonicalDetail(String detail) {
        if (detail == null) {
            return "null";
        }
        String trimmed = detail.trim();
        if (!trimmed.isEmpty() && (trimmed.charAt(0) == '{' || trimmed.charAt(0) == '[')) {
            try {
                JsonNode node = JSON.readTree(detail);
                if (node.isObject() || node.isArray()) {
                    return writeNode(node);
                }
            } catch (JsonProcessingException ignored) {
                // Stored text that only looks like JSON stays a JSON string.
            }
        }
        return jsonString(detail);
    }

    private static void appendField(StringBuilder body, boolean first, String name, String rawJsonValue) {
        if (!first) {
            body.append(',');
        }
        body.append(jsonString(name)).append(':').append(rawJsonValue);
    }

    static String jsonString(String value) {
        StringBuilder body = new StringBuilder(value.length() + 2);
        body.append('"');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"' -> body.append("\\\"");
                case '\\' -> body.append("\\\\");
                case '\b' -> body.append("\\b");
                case '\f' -> body.append("\\f");
                case '\n' -> body.append("\\n");
                case '\r' -> body.append("\\r");
                case '\t' -> body.append("\\t");
                default -> {
                    if (c < 0x20) {
                        body.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                    } else {
                        body.append(c);
                    }
                }
            }
        }
        body.append('"');
        return body.toString();
    }

    private static String writeNode(JsonNode node) {
        if (node == null || node.isNull() || node.isMissingNode()) {
            return "null";
        }
        if (node.isTextual()) {
            return jsonString(node.textValue());
        }
        if (node.isBoolean()) {
            return node.booleanValue() ? "true" : "false";
        }
        if (node.isNumber()) {
            return writeNumber(node);
        }
        if (node.isArray()) {
            StringBuilder body = new StringBuilder();
            body.append('[');
            for (int i = 0; i < node.size(); i++) {
                if (i > 0) {
                    body.append(',');
                }
                body.append(writeNode(node.get(i)));
            }
            body.append(']');
            return body.toString();
        }
        if (node.isObject()) {
            List<String> names = new ArrayList<>();
            node.fieldNames().forEachRemaining(names::add);
            names.sort(Comparator.naturalOrder());
            StringBuilder body = new StringBuilder();
            body.append('{');
            for (int i = 0; i < names.size(); i++) {
                if (i > 0) {
                    body.append(',');
                }
                String name = names.get(i);
                body.append(jsonString(name)).append(':').append(writeNode(node.get(name)));
            }
            body.append('}');
            return body.toString();
        }
        throw new IllegalArgumentException("Unsupported JSON value in audit detail");
    }

    private static String writeNumber(JsonNode node) {
        BigDecimal decimal = node.decimalValue().stripTrailingZeros();
        if (decimal.scale() <= 0) {
            return decimal.toBigInteger().toString();
        }
        return decimal.toPlainString();
    }
}
