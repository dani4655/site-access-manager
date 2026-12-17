package dev.fridman.siteaccess.audit;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;

class AuditCanonicalSerializerTest {

    private static final String GENESIS = AuditCanonicalSerializer.GENESIS_PREV_HASH;

    private final AuditCanonicalSerializer serializer = new AuditCanonicalSerializer();

    @Test
    void entryJsonIsStableAndHashesWithSha256() {
        AuditChainRecord record = new AuditChainRecord(
                7,
                Instant.parse("2026-03-01T00:00:00Z"),
                null,
                "GATE_CHECK_IN",
                "GATE_EVENT",
                "15",
                "gate=Gate A",
                GENESIS);
        String json = serializer.serialize(record);
        assertThat(json).isEqualTo(
                "{\"action\":\"GATE_CHECK_IN\",\"actor\":null,\"detail\":\"gate=Gate A\",\"entityId\":\"15\","
                        + "\"entityType\":\"GATE_EVENT\",\"occurredAt\":\"2026-03-01T00:00:00.000000Z\","
                        + "\"prevHash\":\"" + GENESIS + "\",\"seq\":7}");
        assertThat(serializer.entryHash(record)).isEqualTo(sha256(json));
        assertThat(serializer.entryHash(record)).hasSize(64);
    }

    @Test
    void detailObjectFieldOrderDoesNotChangeTheHash() {
        String leftDetail = "{\"b\":1,\"a\":{\"d\":true,\"c\":\"x\"},\"n\":1.0}";
        String rightDetail = "{ \"a\" : { \"c\" : \"x\", \"d\" : true }, \"n\" : 1, \"b\" : 1 }";
        AuditChainRecord left = sample(leftDetail);
        AuditChainRecord right = sample(rightDetail);
        assertThat(serializer.canonicalDetail(leftDetail))
                .isEqualTo("{\"a\":{\"c\":\"x\",\"d\":true},\"b\":1,\"n\":1}");
        assertThat(serializer.serialize(left)).isEqualTo(serializer.serialize(right));
        assertThat(serializer.entryHash(left)).isEqualTo(serializer.entryHash(right));
    }

    @Test
    void plainDetailIsAJsonStringAndEscapesControls() {
        assertThat(serializer.canonicalDetail("say \"hi\"\n")).isEqualTo("\"say \\\"hi\\\"\\n\"");
        assertThat(serializer.canonicalDetail(null)).isEqualTo("null");
        assertThat(serializer.canonicalDetail("not {json")).isEqualTo("\"not {json\"");
    }

    @Test
    void timestampUsesMicroseconds() {
        AuditChainRecord record = sample("note");
        AuditChainRecord withNanos = new AuditChainRecord(
                record.seq(),
                Instant.parse("2026-06-01T12:30:00.123456789Z"),
                4L,
                record.action(),
                record.entityType(),
                record.entityId(),
                record.detail(),
                record.prevHash());
        assertThat(serializer.serialize(withNanos)).contains("\"occurredAt\":\"2026-06-01T12:30:00.123456Z\"");
    }

    @Test
    void genesisIsSixtyFourZerosAndSha256MatchesTheKnownVector() {
        assertThat(GENESIS).hasSize(64).matches("0+");
        assertThat(AuditHasher.sha256Hex("abc".getBytes(StandardCharsets.UTF_8)))
                .isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
    }

    @Test
    void checkpointPayloadOrdersKeysAndMatchesHmac() throws Exception {
        String payload = serializer.checkpointPayload(12, GENESIS);
        assertThat(payload).isEqualTo("{\"headHash\":\"" + GENESIS + "\",\"headSeq\":12}");
        String key = "test-only-audit-hmac-key-not-a-secret";
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        String expected = hex(mac.doFinal(payload.getBytes(StandardCharsets.UTF_8)));
        assertThat(serializer.checkpointSignature(key, 12, GENESIS)).isEqualTo(expected);
        assertThat(serializer.checkpointSignature("other-key", 12, GENESIS)).isNotEqualTo(expected);
    }

    private static AuditChainRecord sample(String detail) {
        return new AuditChainRecord(
                2,
                Instant.parse("2026-06-01T12:30:00Z"),
                4L,
                "PERMIT_APPROVED",
                "PERMIT",
                "9",
                detail,
                GENESIS);
    }

    private static String sha256(String value) {
        return AuditHasher.sha256Hex(value);
    }

    private static String hex(byte[] digest) {
        StringBuilder body = new StringBuilder(digest.length * 2);
        for (byte bite : digest) {
            body.append(String.format("%02x", bite));
        }
        return body.toString();
    }

    @Test
    void hasherAgreesWithMessageDigest() throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest("abc".getBytes(StandardCharsets.UTF_8));
        assertThat(AuditHasher.sha256Hex("abc")).isEqualTo(hex(digest));
    }
}
