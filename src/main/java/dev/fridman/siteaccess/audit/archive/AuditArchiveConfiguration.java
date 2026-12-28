package dev.fridman.siteaccess.audit.archive;

import dev.fridman.siteaccess.config.AuditArchiveProperties;
import java.net.URI;
import java.time.Clock;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3ClientBuilder;

@Configuration
@ConditionalOnProperty(prefix = "app.audit.archive", name = "enabled", havingValue = "true")
public class AuditArchiveConfiguration {

    @Bean(destroyMethod = "close")
    S3Client auditArchiveS3Client(AuditArchiveProperties properties) {
        if (properties.bucket() == null || properties.bucket().isBlank()) {
            throw new IllegalStateException("app.audit.archive.bucket must be set when the archive is enabled");
        }
        S3ClientBuilder builder = S3Client.builder()
                .region(Region.of(properties.region()))
                .httpClientBuilder(UrlConnectionHttpClient.builder());
        if (properties.hasEndpoint()) {
            builder.endpointOverride(URI.create(properties.endpoint()));
        }
        if (properties.pathStyleAccess()) {
            builder.forcePathStyle(true);
        }
        if (properties.hasStaticCredentials()) {
            builder.credentialsProvider(StaticCredentialsProvider.create(
                    AwsBasicCredentials.create(properties.accessKey(), properties.secretKey())));
        } else {
            builder.credentialsProvider(DefaultCredentialsProvider.create());
        }
        return builder.build();
    }

    @Bean
    S3AuditArchiveStorage auditArchiveStorage(
            S3Client auditArchiveS3Client, AuditArchiveProperties properties, Clock clock) {
        return new S3AuditArchiveStorage(auditArchiveS3Client, properties, clock);
    }
}
