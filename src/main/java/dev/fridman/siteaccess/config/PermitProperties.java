package dev.fridman.siteaccess.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app.permit")
public record PermitProperties(int maxDurationDays) {
}
