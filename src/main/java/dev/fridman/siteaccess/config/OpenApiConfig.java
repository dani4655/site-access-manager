package dev.fridman.siteaccess.config;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class OpenApiConfig {

    @Bean
    OpenAPI siteAccessOpenApi() {
        return new OpenAPI()
                .info(new Info()
                        .title("Site Access Manager API")
                        .version("1.0.0")
                        .description("""
                                Entry permits, gate events, and watchlist control for a secured industrial site.
                                Authenticate with POST /api/v1/auth/login and send the access token as a Bearer JWT.
                                A refused entry is stored as a DENIED gate event and returned with outcome DENIED."""))
                .addSecurityItem(new SecurityRequirement().addList("bearerAuth"))
                .components(new Components().addSecuritySchemes("bearerAuth",
                        new SecurityScheme()
                                .name("bearerAuth")
                                .type(SecurityScheme.Type.HTTP)
                                .scheme("bearer")
                                .bearerFormat("JWT")));
    }
}
