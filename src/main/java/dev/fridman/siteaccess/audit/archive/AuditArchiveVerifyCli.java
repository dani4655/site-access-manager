package dev.fridman.siteaccess.audit.archive;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import dev.fridman.siteaccess.config.AuditArchiveProperties;
import java.net.URI;
import java.time.Clock;
import java.time.LocalDate;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3ClientBuilder;

/**
 * Standalone verifier. Downloads one day's segment and manifest from S3 or a LocalStack
 * endpoint and prints the same structured result as the admin API.
 *
 * <pre>
 * mvn -B -Pverify-audit-archive -Daudit.archive.date=2026-12-27
 * </pre>
 */
public final class AuditArchiveVerifyCli {

    private AuditArchiveVerifyCli() {
    }

    public static void main(String[] args) throws Exception {
        String dateValue = firstNonBlank(System.getProperty("audit.archive.date"), arg(args, 0), env("AUDIT_ARCHIVE_DATE"));
        if (dateValue == null) {
            System.err.println("date is required: -Daudit.archive.date=YYYY-MM-DD");
            System.exit(2);
        }
        LocalDate date = AuditArchiveVerificationService.parseDate(dateValue);
        AuditArchiveProperties properties = propertiesFromEnvironment();
        try (S3Client s3 = s3Client(properties)) {
            S3AuditArchiveStorage storage = new S3AuditArchiveStorage(s3, properties, Clock.systemUTC());
            AuditArchiveVerificationService verification =
                    new AuditArchiveVerificationService(properties, storage, null);
            AuditArchiveVerification result = verification.verify(date);
            ObjectMapper json = new ObjectMapper()
                    .registerModule(new JavaTimeModule())
                    .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
            System.out.println(json.writeValueAsString(result));
            System.exit(result.intact() ? 0 : 1);
        }
    }

    static AuditArchiveProperties propertiesFromEnvironment() {
        String endpoint = firstNonBlank(env("APP_AUDIT_ARCHIVE_ENDPOINT"), env("AWS_ENDPOINT_URL"));
        return new AuditArchiveProperties(
                true,
                required("APP_AUDIT_ARCHIVE_BUCKET"),
                firstNonBlank(env("APP_AUDIT_ARCHIVE_PREFIX"), "audit-archive"),
                firstNonBlank(env("APP_AUDIT_ARCHIVE_REGION"), env("AWS_REGION"), "eu-west-1"),
                endpoint == null ? "" : endpoint,
                firstNonBlank(env("APP_AUDIT_ARCHIVE_ACCESS_KEY"), env("AWS_ACCESS_KEY_ID"), ""),
                firstNonBlank(env("APP_AUDIT_ARCHIVE_SECRET_KEY"), env("AWS_SECRET_ACCESS_KEY"), ""),
                "0 15 0 * * *",
                365,
                firstNonBlank(env("APP_AUDIT_ARCHIVE_KMS_KEY_ID"), ""),
                endpoint != null);
    }

    static S3Client s3Client(AuditArchiveProperties properties) {
        S3ClientBuilder builder = S3Client.builder()
                .region(Region.of(properties.region()))
                .httpClientBuilder(UrlConnectionHttpClient.builder());
        if (properties.hasEndpoint()) {
            builder.endpointOverride(URI.create(properties.endpoint())).forcePathStyle(true);
        }
        if (properties.hasStaticCredentials()) {
            builder.credentialsProvider(StaticCredentialsProvider.create(
                    AwsBasicCredentials.create(properties.accessKey(), properties.secretKey())));
        } else {
            builder.credentialsProvider(DefaultCredentialsProvider.create());
        }
        return builder.build();
    }

    private static String required(String name) {
        String value = env(name);
        if (value == null) {
            throw new IllegalStateException(name + " must be set");
        }
        return value;
    }

    private static String env(String name) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? null : value;
    }

    private static String arg(String[] args, int index) {
        if (args == null || args.length <= index || args[index] == null || args[index].isBlank()) {
            return null;
        }
        return args[index];
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value;
            }
        }
        return null;
    }
}
