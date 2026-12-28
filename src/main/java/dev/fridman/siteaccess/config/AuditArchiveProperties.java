package dev.fridman.siteaccess.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app.audit.archive")
public record AuditArchiveProperties(
        boolean enabled,
        String bucket,
        String prefix,
        String region,
        String endpoint,
        String accessKey,
        String secretKey,
        String cron,
        int objectLockRetentionDays,
        String kmsKeyId,
        boolean pathStyleAccess) {

    public AuditArchiveProperties {
        if (prefix == null || prefix.isBlank()) {
            prefix = "audit-archive";
        }
        if (region == null || region.isBlank()) {
            region = "eu-west-1";
        }
        if (cron == null || cron.isBlank()) {
            cron = "0 15 0 * * *";
        }
        if (objectLockRetentionDays <= 0) {
            objectLockRetentionDays = 365;
        }
        if (endpoint != null && !endpoint.isBlank()) {
            pathStyleAccess = true;
        }
    }

    public boolean hasEndpoint() {
        return endpoint != null && !endpoint.isBlank();
    }

    public boolean hasStaticCredentials() {
        return accessKey != null && !accessKey.isBlank() && secretKey != null && !secretKey.isBlank();
    }

    public boolean hasKmsKey() {
        return kmsKeyId != null && !kmsKeyId.isBlank();
    }

    public String normalizedPrefix() {
        String value = prefix.endsWith("/") ? prefix.substring(0, prefix.length() - 1) : prefix;
        return value.startsWith("/") ? value.substring(1) : value;
    }
}
