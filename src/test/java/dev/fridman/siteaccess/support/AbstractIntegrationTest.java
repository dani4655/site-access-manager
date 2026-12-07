package dev.fridman.siteaccess.support;

import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultMatcher;
import org.testcontainers.containers.PostgreSQLContainer;

@SpringBootTest
@AutoConfigureMockMvc
public abstract class AbstractIntegrationTest {

    protected static final String PASSWORD = "GatePass#123";

    @SuppressWarnings("resource")
    protected static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    static {
        POSTGRES.start();
    }

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @Autowired
    protected MockMvc mockMvc;

    @Autowired
    protected ObjectMapper json;

    protected String login(String username, String password) throws Exception {
        JsonNode body = read(mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("username", username, "password", password))))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString());
        return body.get("accessToken").asText();
    }

    protected JsonNode postJson(String token, String path, Object body, ResultMatcher expected) throws Exception {
        var request = post(path).contentType(MediaType.APPLICATION_JSON);
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        if (body != null) {
            request.content(json.writeValueAsString(body));
        }
        String content = mockMvc.perform(request).andExpect(expected).andReturn().getResponse().getContentAsString();
        return read(content);
    }

    protected JsonNode getJson(String token, String path, ResultMatcher expected) throws Exception {
        String content = mockMvc.perform(get(path).header("Authorization", "Bearer " + token))
                .andExpect(expected)
                .andReturn()
                .getResponse()
                .getContentAsString();
        return read(content);
    }

    protected World newWorld() throws Exception {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String admin = login(TestAdminSeeder.USERNAME, TestAdminSeeder.PASSWORD);
        JsonNode site = postJson(admin, "/api/v1/sites", Map.of(
                "code", "S" + suffix,
                "name", "Test Campus " + suffix,
                "address", "1 Test Road",
                "timezone", "UTC"), status().isCreated());
        long siteId = site.get("id").asLong();
        long lobby = zone(admin, siteId, "LOBBY", "PUBLIC", false);
        long production = zone(admin, siteId, "PRODUCTION", "CONTROLLED", false);
        long cleanroom = zone(admin, siteId, "CLEANROOM", "RESTRICTED", true);

        long hostPerson = employee(admin, suffix, "host", "Host");
        long managerPerson = employee(admin, suffix, "manager", "Manager");
        long guardPerson = employee(admin, suffix, "guard", "Guard");
        String hostUser = "host-" + suffix;
        String managerUser = "manager-" + suffix;
        String guardUser = "guard-" + suffix;
        postJson(admin, "/api/v1/users", user(hostUser, "HOST_EMPLOYEE", hostPerson), status().isCreated());
        postJson(admin, "/api/v1/users", user(managerUser, "SECURITY_MANAGER", managerPerson), status().isCreated());
        postJson(admin, "/api/v1/users", user(guardUser, "GUARD", guardPerson), status().isCreated());

        World world = new World();
        world.suffix = suffix;
        world.siteId = siteId;
        world.lobbyId = lobby;
        world.productionId = production;
        world.cleanroomId = cleanroom;
        world.hostPersonId = hostPerson;
        world.adminToken = admin;
        world.hostToken = login(hostUser, PASSWORD);
        world.managerToken = login(managerUser, PASSWORD);
        world.guardToken = login(guardUser, PASSWORD);
        return world;
    }

    protected long visitor(World world, String name) throws Exception {
        JsonNode person = postJson(world.hostToken, "/api/v1/people", Map.of(
                "personType", "VISITOR",
                "fullName", name + " " + world.suffix,
                "email", name.toLowerCase() + "." + world.suffix + "@example.com",
                "company", "Example Vendors",
                "documentId", "DOC-" + name + "-" + world.suffix), status().isCreated());
        return person.get("id").asLong();
    }

    protected void train(String token, long personId, String code, LocalDate validUntil) throws Exception {
        postJson(token, "/api/v1/people/" + personId + "/trainings", Map.of(
                "trainingCode", code,
                "completedOn", LocalDate.now().minusDays(3).toString(),
                "validUntil", validUntil.toString(),
                "certificateRef", code + "-" + personId), status().isCreated());
    }

    protected JsonNode requestPermit(String token, World world, long subjectId, List<Long> zones, Instant until) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("siteId", world.siteId);
        body.put("subjectId", subjectId);
        body.put("hostId", world.hostPersonId);
        body.put("purpose", "Install a metrology cabinet");
        body.put("validFrom", Instant.now().minus(5, ChronoUnit.MINUTES).toString());
        body.put("validUntil", until.toString());
        body.put("zoneIds", zones);
        return postJson(token, "/api/v1/permits", body, status().isCreated());
    }

    private long zone(String token, long siteId, String code, String sensitivity, boolean escort) throws Exception {
        JsonNode zone = postJson(token, "/api/v1/sites/" + siteId + "/zones", Map.of(
                "code", code,
                "name", code,
                "sensitivity", sensitivity,
                "escortRequired", escort), status().isCreated());
        return zone.get("id").asLong();
    }

    private long employee(String token, String suffix, String roleName, String title) throws Exception {
        JsonNode person = postJson(token, "/api/v1/people", Map.of(
                "personType", "EMPLOYEE",
                "fullName", title + " " + suffix,
                "email", roleName + "." + suffix + "@helios.example",
                "company", "Helios Fabrication",
                "employeeNumber", roleName.toUpperCase() + "-" + suffix,
                "department", "Security",
                "jobTitle", title), status().isCreated());
        return person.get("id").asLong();
    }

    private Map<String, Object> user(String username, String role, long personId) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("username", username);
        body.put("password", PASSWORD);
        body.put("role", role);
        body.put("personId", personId);
        return body;
    }

    private JsonNode read(String content) throws Exception {
        if (content == null || content.isBlank()) {
            return json.createObjectNode();
        }
        return json.readTree(content);
    }

    public static final class World {
        public String suffix;
        public long siteId;
        public long lobbyId;
        public long productionId;
        public long cleanroomId;
        public long hostPersonId;
        public String adminToken;
        public String hostToken;
        public String managerToken;
        public String guardToken;
    }
}
