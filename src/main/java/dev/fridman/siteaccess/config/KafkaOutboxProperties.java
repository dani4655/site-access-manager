package dev.fridman.siteaccess.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app.kafka")
public record KafkaOutboxProperties(boolean enabled, String bootstrapServers) {
}
