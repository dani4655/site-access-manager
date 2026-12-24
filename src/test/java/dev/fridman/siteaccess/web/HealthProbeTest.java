package dev.fridman.siteaccess.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import dev.fridman.siteaccess.support.AbstractIntegrationTest;
import org.junit.jupiter.api.Test;

class HealthProbeTest extends AbstractIntegrationTest {

    @Test
    void kubernetesProbeGroupsAreUp() throws Exception {
        assertProbe("/actuator/health/liveness");
        assertProbe("/actuator/health/readiness");
        assertProbe("/actuator/health/startup");
    }

    private void assertProbe(String path) throws Exception {
        String body = mockMvc.perform(get(path))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
        JsonNode jsonBody = json.readTree(body);
        System.out.println("PROBE_RESULT path=" + path + " status=" + jsonBody.get("status").asText());
        assertThat(jsonBody.get("status").asText()).isEqualTo("UP");
    }
}
