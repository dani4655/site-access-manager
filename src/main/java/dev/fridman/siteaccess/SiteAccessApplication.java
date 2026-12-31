package dev.fridman.siteaccess;

import dev.fridman.siteaccess.config.AuditArchiveProperties;
import dev.fridman.siteaccess.config.AuditIntegrityProperties;
import dev.fridman.siteaccess.config.IdempotencyProperties;
import dev.fridman.siteaccess.config.JwtProperties;
import dev.fridman.siteaccess.config.KafkaOutboxProperties;
import dev.fridman.siteaccess.config.LoginProtectionProperties;
import dev.fridman.siteaccess.config.MusterProperties;
import dev.fridman.siteaccess.config.OutboxProperties;
import dev.fridman.siteaccess.config.PermitProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.kafka.autoconfigure.KafkaAutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication(exclude = KafkaAutoConfiguration.class)
@EnableScheduling
@EnableConfigurationProperties({
    JwtProperties.class,
    PermitProperties.class,
    KafkaOutboxProperties.class,
    OutboxProperties.class,
    IdempotencyProperties.class,
    LoginProtectionProperties.class,
    AuditIntegrityProperties.class,
    AuditArchiveProperties.class,
    MusterProperties.class
})
public class SiteAccessApplication {

    public static void main(String[] args) {
        SpringApplication.run(SiteAccessApplication.class, args);
    }
}
