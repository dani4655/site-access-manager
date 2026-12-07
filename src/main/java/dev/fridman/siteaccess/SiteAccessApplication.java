package dev.fridman.siteaccess;

import dev.fridman.siteaccess.config.JwtProperties;
import dev.fridman.siteaccess.config.PermitProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
@EnableConfigurationProperties({JwtProperties.class, PermitProperties.class})
public class SiteAccessApplication {

    public static void main(String[] args) {
        SpringApplication.run(SiteAccessApplication.class, args);
    }
}
