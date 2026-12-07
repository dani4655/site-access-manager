package dev.fridman.siteaccess.web;

import static org.hamcrest.Matchers.notNullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.fridman.siteaccess.support.AbstractIntegrationTest;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;

class SecurityAccessTest extends AbstractIntegrationTest {

    @Test
    void missingTokenIsRejectedAndTheApiDocumentIsPublic() throws Exception {
        mockMvc.perform(get("/api/v1/sites"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.title").value("Unauthorized"));

        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"admin\",\"password\":\"wrong-password\"}"))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.info.title").value("Site Access Manager API"))
                .andExpect(jsonPath("$.paths['/api/v1/gates/check-in']").value(notNullValue()));
    }

    @Test
    void validationErrorsNameTheField() throws Exception {
        String admin = login("admin", "TestAdmin#1");
        mockMvc.perform(post("/api/v1/sites")
                        .header("Authorization", "Bearer " + admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"No code\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fieldErrors[0].field").value(notNullValue()));
    }

    @Test
    void hostsCannotCreateSitesAndGuardsCannotApprove() throws Exception {
        World world = newWorld();
        mockMvc.perform(post("/api/v1/sites")
                        .header("Authorization", "Bearer " + world.hostToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"code":"NOPE01","name":"Blocked","timezone":"UTC"}
                                """))
                .andExpect(status().isForbidden());

        long visitorId = visitor(world, "Rina");
        train(world.managerToken, visitorId, "SITE_INDUCTION", java.time.LocalDate.now().plusDays(10));
        var permit = requestPermit(world.hostToken, world, visitorId, java.util.List.of(world.productionId),
                Instant.now().plus(4, ChronoUnit.HOURS));

        mockMvc.perform(post("/api/v1/permits/" + permit.get("id").asLong() + "/approve")
                        .header("Authorization", "Bearer " + world.guardToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isForbidden());

        mockMvc.perform(get("/api/v1/sites/" + world.siteId + "/on-site")
                        .header("Authorization", "Bearer " + world.hostToken))
                .andExpect(status().isForbidden());

        mockMvc.perform(get("/api/v1/audit")
                        .header("Authorization", "Bearer " + world.guardToken))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.title").value("Forbidden"));
    }
}
