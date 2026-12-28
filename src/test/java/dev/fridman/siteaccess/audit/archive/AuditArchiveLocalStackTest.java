package dev.fridman.siteaccess.audit.archive;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import dev.fridman.siteaccess.audit.AuditCanonicalSerializer;
import dev.fridman.siteaccess.audit.AuditChainRecord;
import dev.fridman.siteaccess.support.AbstractIntegrationTest;
import java.net.URI;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.localstack.LocalStackContainer;
import org.testcontainers.containers.localstack.LocalStackContainer.Service;
import org.testcontainers.utility.DockerImageName;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.CreateBucketRequest;
import software.amazon.awssdk.services.s3.model.DefaultRetention;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Request;
import software.amazon.awssdk.services.s3.model.ObjectLockConfiguration;
import software.amazon.awssdk.services.s3.model.ObjectLockEnabled;
import software.amazon.awssdk.services.s3.model.ObjectLockRetentionMode;
import software.amazon.awssdk.services.s3.model.ObjectLockRule;
import software.amazon.awssdk.services.s3.model.PutObjectLockConfigurationRequest;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AuditArchiveLocalStackTest extends AbstractIntegrationTest {

    private static final String BUCKET = "audit-archive-test";
    private static final String PREFIX = "audit-archive";
    private static final LocalDate DAY_ONE = LocalDate.parse("2099-06-01");
    private static final LocalDate DAY_TWO = LocalDate.parse("2099-06-02");

    @SuppressWarnings("resource")
    static final LocalStackContainer LOCALSTACK = new LocalStackContainer(
            DockerImageName.parse("localstack/localstack:3.8"))
            .withServices(Service.S3);

    static {
        LOCALSTACK.start();
    }

    @DynamicPropertySource
    static void archive(DynamicPropertyRegistry registry) {
        registry.add("app.audit.archive.enabled", () -> "true");
        registry.add("app.audit.archive.bucket", () -> BUCKET);
        registry.add("app.audit.archive.prefix", () -> PREFIX);
        registry.add("app.audit.archive.region", LOCALSTACK::getRegion);
        registry.add("app.audit.archive.endpoint", () -> LOCALSTACK.getEndpointOverride(Service.S3).toString());
        registry.add("app.audit.archive.access-key", LOCALSTACK::getAccessKey);
        registry.add("app.audit.archive.secret-key", LOCALSTACK::getSecretKey);
        registry.add("app.audit.archive.path-style-access", () -> "true");
        registry.add("app.audit.archive.object-lock-retention-days", () -> "1");
    }

    @Autowired
    private AuditArchiveService archive;

    @Autowired
    private AuditArchiveVerificationService verification;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private AuditCanonicalSerializer serializer;

    private S3Client s3;

    @BeforeAll
    void createLockedBucket() {
        s3 = S3Client.builder()
                .endpointOverride(URI.create(LOCALSTACK.getEndpointOverride(Service.S3).toString()))
                .region(Region.of(LOCALSTACK.getRegion()))
                .forcePathStyle(true)
                .credentialsProvider(StaticCredentialsProvider.create(
                        AwsBasicCredentials.create(LOCALSTACK.getAccessKey(), LOCALSTACK.getSecretKey())))
                .httpClientBuilder(UrlConnectionHttpClient.builder())
                .build();
        s3.createBucket(CreateBucketRequest.builder()
                .bucket(BUCKET)
                .objectLockEnabledForBucket(true)
                .build());
        s3.putObjectLockConfiguration(PutObjectLockConfigurationRequest.builder()
                .bucket(BUCKET)
                .objectLockConfiguration(ObjectLockConfiguration.builder()
                        .objectLockEnabled(ObjectLockEnabled.ENABLED)
                        .rule(ObjectLockRule.builder()
                                .defaultRetention(DefaultRetention.builder()
                                        .mode(ObjectLockRetentionMode.COMPLIANCE)
                                        .days(1)
                                        .build())
                                .build())
                        .build())
                .build());
    }

    @Test
    void uploadsDailySegmentsIdempotentlyAndVerifiesTwoChainedDays() throws Exception {
        appendDay(DAY_ONE, 3);
        appendDay(DAY_TWO, 2);

        AuditArchiveExportResult first = archive.archive(DAY_ONE);
        AuditArchiveExportResult second = archive.archive(DAY_TWO);
        System.out.println("AUDIT_ARCHIVE_IT upload day1=" + first + " day2=" + second);
        assertThat(first.outcome()).isEqualTo(AuditArchiveExportResult.UPLOADED);
        assertThat(second.outcome()).isEqualTo(AuditArchiveExportResult.UPLOADED);
        assertThat(first.recordCount()).isEqualTo(3);
        assertThat(second.recordCount()).isEqualTo(2);
        assertThat(keysFor(DAY_ONE)).containsExactlyInAnyOrder(
                AuditArchiveKeys.segmentKey(PREFIX, DAY_ONE),
                AuditArchiveKeys.manifestKey(PREFIX, DAY_ONE));
        assertThat(keysFor(DAY_TWO)).hasSize(2);

        AuditArchiveExportResult rerun = archive.archive(DAY_ONE);
        System.out.println("AUDIT_ARCHIVE_IT rerun=" + rerun + " keys=" + keysFor(DAY_ONE));
        assertThat(rerun.outcome()).isEqualTo(AuditArchiveExportResult.SKIPPED);
        assertThat(rerun.sha256()).isEqualTo(first.sha256());
        assertThat(keysFor(DAY_ONE)).hasSize(2);

        AuditArchiveVerification dayOne = verification.verify(DAY_ONE);
        AuditArchiveVerification dayTwo = verification.verify(DAY_TWO);
        System.out.println("AUDIT_ARCHIVE_IT verify day1=" + dayOne);
        System.out.println("AUDIT_ARCHIVE_IT verify day2=" + dayTwo);
        assertThat(dayOne.status()).isEqualTo(AuditArchiveVerification.OK);
        assertThat(dayOne.verifiedRecordCount()).isEqualTo(3);
        assertThat(dayTwo.status()).isEqualTo(AuditArchiveVerification.OK);
        assertThat(dayTwo.verifiedRecordCount()).isEqualTo(2);
        assertThat(dayTwo.previousSegmentContinuity()).isEqualTo(AuditArchiveVerification.CONTINUITY_OK);
        assertThat(dayTwo.firstHash()).isNotBlank();
        assertThat(dayOne.lastHash()).isEqualTo(manifest(DAY_TWO).previousSegmentLastHash());

        String admin = login("admin", "TestAdmin#1");
        JsonNode api = postJson(admin, "/api/admin/audit-archive/" + DAY_TWO + "/verify", null, status().isOk());
        System.out.println("AUDIT_ARCHIVE_IT api=" + api);
        assertThat(api.get("status").asText()).isEqualTo(AuditArchiveVerification.OK);
        assertThat(api.get("verifiedRecordCount").asLong()).isEqualTo(2);
        assertThat(api.get("previousSegmentContinuity").asText()).isEqualTo(AuditArchiveVerification.CONTINUITY_OK);

        World world = newWorld();
        mockMvc.perform(post("/api/admin/audit-archive/" + DAY_ONE + "/verify")
                        .header("Authorization", "Bearer " + world.managerToken))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/admin/audit-archive/" + DAY_ONE + "/verify"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void detectsTamperedGzipChecksumAndTamperedRecord() throws Exception {
        LocalDate day = LocalDate.parse("2099-06-03");
        appendDay(day, 3);
        AuditArchiveExportResult uploaded = archive.archive(day);
        assertThat(uploaded.outcome()).isEqualTo(AuditArchiveExportResult.UPLOADED);

        byte[] originalGzip = get(AuditArchiveKeys.segmentKey(PREFIX, day));
        byte[] originalManifest = get(AuditArchiveKeys.manifestKey(PREFIX, day));
        byte[] flipped = originalGzip.clone();
        flipped[flipped.length - 1] ^= 0x01;
        put(AuditArchiveKeys.segmentKey(PREFIX, day), flipped, "application/gzip");

        AuditArchiveVerification checksum = verification.verify(day);
        System.out.println("AUDIT_ARCHIVE_IT checksum-tamper=" + checksum);
        assertThat(checksum.status()).isEqualTo(AuditArchiveVerification.BROKEN);
        assertThat(checksum.reason()).isEqualTo(AuditArchiveVerification.CHECKSUM_MISMATCH);
        assertThat(checksum.expectedHash()).isEqualTo(uploaded.sha256());
        assertThat(checksum.actualHash()).isEqualTo(AuditArchiveJsonl.sha256(flipped));

        put(AuditArchiveKeys.segmentKey(PREFIX, day), originalGzip, "application/gzip");
        put(AuditArchiveKeys.manifestKey(PREFIX, day), originalManifest, "application/json");

        List<AuditArchiveEntry> entries = new ArrayList<>(AuditArchiveJsonl.readGzip(originalGzip));
        AuditArchiveEntry broken = entries.get(1);
        entries.set(1, new AuditArchiveEntry(
                broken.id(),
                broken.seq(),
                broken.occurredAt(),
                broken.actorId(),
                broken.action(),
                broken.entityType(),
                broken.entityId(),
                broken.siteId(),
                "tampered-payload",
                broken.prevHash(),
                broken.entryHash()));
        byte[] tamperedGzip = AuditArchiveJsonl.gzip(entries);
        AuditArchiveManifest stored = AuditArchiveManifestFactory.fromJsonBytes(originalManifest);
        AuditArchiveManifest rewritten = new AuditArchiveManifest(
                stored.date(),
                stored.fromTimestamp(),
                stored.toTimestamp(),
                stored.recordCount(),
                stored.firstHash(),
                stored.lastHash(),
                stored.previousSegmentLastHash(),
                AuditArchiveJsonl.sha256(tamperedGzip));
        put(AuditArchiveKeys.segmentKey(PREFIX, day), tamperedGzip, "application/gzip");
        put(AuditArchiveKeys.manifestKey(PREFIX, day), AuditArchiveManifestFactory.toJsonBytes(rewritten), "application/json");

        AuditArchiveVerification payload = verification.verify(day);
        System.out.println("AUDIT_ARCHIVE_IT payload-tamper=" + payload);
        assertThat(payload.status()).isEqualTo(AuditArchiveVerification.BROKEN);
        assertThat(payload.reason()).isEqualTo(AuditArchiveVerification.HASH_MISMATCH);
        assertThat(payload.firstBrokenSeq()).isEqualTo(broken.seq());
        assertThat(payload.firstBrokenId()).isEqualTo(broken.id());
        assertThat(payload.actualHash()).isEqualTo(broken.entryHash());
        assertThat(payload.expectedHash()).isNotEqualTo(broken.entryHash());

        String admin = login("admin", "TestAdmin#1");
        JsonNode api = postJson(admin, "/api/admin/audit-archive/" + day + "/verify", null, status().isOk());
        assertThat(api.get("status").asText()).isEqualTo(AuditArchiveVerification.BROKEN);
        assertThat(api.get("firstBrokenSeq").asLong()).isEqualTo(broken.seq());
    }

    private void appendDay(LocalDate day, int count) {
        Head head = head();
        long seq = head.seq();
        String prev = head.hash();
        for (int i = 0; i < count; i++) {
            seq++;
            Instant occurredAt = day.atTime(8, i).toInstant(ZoneOffset.UTC);
            String detail = "archive-" + day + "-" + seq;
            String entityId = Long.toString(seq);
            String entryHash = serializer.entryHash(new AuditChainRecord(
                    seq, occurredAt, null, "SITE_CREATED", "SITE", entityId, detail, prev));
            jdbc.update("""
                    INSERT INTO audit_log (
                        occurred_at, actor_id, action, entity_type, entity_id, site_id, detail,
                        seq, prev_hash, entry_hash)
                    VALUES (?, NULL, 'SITE_CREATED', 'SITE', ?, NULL, ?, ?, ?, ?)
                    """,
                    Timestamp.from(occurredAt),
                    entityId,
                    detail,
                    seq,
                    prev,
                    entryHash);
            prev = entryHash;
        }
    }

    private Head head() {
        List<Head> rows = jdbc.query(
                "SELECT seq, entry_hash FROM audit_log ORDER BY seq DESC LIMIT 1",
                (rs, rowNum) -> new Head(rs.getLong("seq"), rs.getString("entry_hash")));
        if (rows.isEmpty()) {
            return new Head(0L, AuditCanonicalSerializer.GENESIS_PREV_HASH);
        }
        return rows.get(0);
    }

    private List<String> keysFor(LocalDate date) {
        return s3.listObjectsV2(ListObjectsV2Request.builder()
                        .bucket(BUCKET)
                        .prefix(PREFIX + "/" + date + "/")
                        .build())
                .contents()
                .stream()
                .map(object -> object.key())
                .toList();
    }

    private byte[] get(String key) {
        return s3.getObjectAsBytes(GetObjectRequest.builder().bucket(BUCKET).key(key).build()).asByteArray();
    }

    private void put(String key, byte[] body, String contentType) {
        s3.putObject(
                PutObjectRequest.builder()
                        .bucket(BUCKET)
                        .key(key)
                        .contentType(contentType)
                        .objectLockMode("COMPLIANCE")
                        .objectLockRetainUntilDate(Instant.now().plusSeconds(86_400))
                        .build(),
                RequestBody.fromBytes(body));
    }

    private AuditArchiveManifest manifest(LocalDate date) {
        return AuditArchiveManifestFactory.fromJsonBytes(get(AuditArchiveKeys.manifestKey(PREFIX, date)));
    }

    private record Head(long seq, String hash) {
    }
}
