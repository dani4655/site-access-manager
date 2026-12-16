package dev.fridman.siteaccess.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.fridman.siteaccess.config.LoginProtectionProperties;
import dev.fridman.siteaccess.service.ProtectionMetrics;
import dev.fridman.siteaccess.support.AbstractIntegrationTest;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;

class LoginProtectionTest extends AbstractIntegrationTest {

    @Autowired
    LoginProtectionProperties protection;

    @Autowired
    MeterRegistry meters;

    @Test
    void lockoutReturnsRetryAfterAndAnAuditRow() throws Exception {
        World world = newWorld();
        String username = "guard-" + world.suffix;
        String ip = ip(world.suffix, 8);
        int max = protection.maxFailures();
        double before = total(ProtectionMetrics.LOCKOUTS);

        for (int attempt = 0; attempt < max - 1; attempt++) {
            attemptLogin(username, "wrong-password", ip).andExpect(status().isUnauthorized());
        }

        MvcResult locked = attemptLogin(username, "wrong-password", ip)
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists("Retry-After"))
                .andExpect(jsonPath("$.code").value("LOGIN_LOCKED"))
                .andReturn();
        int retryAfter = Integer.parseInt(locked.getResponse().getHeader("Retry-After"));
        assertThat(retryAfter).isBetween(14 * 60, (int) protection.window().toSeconds());

        attemptLogin(username, PASSWORD, ip)
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists("Retry-After"));

        var audit = getJson(world.managerToken, "/api/v1/audit?action=LOGIN_LOCKED&entityId=" + username, status().isOk());
        int auditRows = audit.get("totalElements").asInt();
        double lockouts = total(ProtectionMetrics.LOCKOUTS) - before;
        System.out.println("login-lockout measured status=429 retryAfter=" + retryAfter
                + " auditRows=" + auditRows
                + " lockouts=" + lockouts
                + " maxFailures=" + max
                + " windowSeconds=" + protection.window().toSeconds());
        assertThat(auditRows).isGreaterThanOrEqualTo(1);
        assertThat(audit.get("items").toString()).contains("LOGIN_LOCKED");
        assertThat(lockouts).isGreaterThanOrEqualTo(2);
    }

    @Test
    void successfulLoginResetsTheFailureCounter() throws Exception {
        World world = newWorld();
        String username = "guard-" + world.suffix;
        String ip = ip(world.suffix, 9);
        int max = protection.maxFailures();
        assertThat(max).isGreaterThanOrEqualTo(2);

        for (int attempt = 0; attempt < max - 1; attempt++) {
            attemptLogin(username, "wrong-password", ip).andExpect(status().isUnauthorized());
        }
        attemptLogin(username, PASSWORD, ip).andExpect(status().isOk());
        MvcResult afterReset = attemptLogin(username, "wrong-password", ip)
                .andExpect(status().isUnauthorized())
                .andReturn();
        System.out.println("login-reset measured failuresBeforeSuccess=" + (max - 1)
                + " statusAfterSuccess=" + afterReset.getResponse().getStatus());
    }

    @Test
    void fiveFailuresOnOneUsernameDoNotLockAnotherUserFromTheSameIp() throws Exception {
        World world = newWorld();
        String userA = "guard-" + world.suffix;
        String userB = "manager-" + world.suffix;
        String ip = ip(world.suffix, 15);
        int userMax = protection.maxFailures();
        int ipMax = protection.maxIpFailures();
        assertThat(ipMax).isGreaterThan(userMax);

        for (int attempt = 0; attempt < userMax - 1; attempt++) {
            attemptLogin(userA, "wrong-password", ip).andExpect(status().isUnauthorized());
        }
        attemptLogin(userA, "wrong-password", ip).andExpect(status().isTooManyRequests());

        MvcResult otherUser = attemptLogin(userB, PASSWORD, ip).andExpect(status().isOk()).andReturn();

        for (int attempt = 0; attempt < ipMax; attempt++) {
            attemptLogin(userA, "wrong-password", ip).andExpect(status().isTooManyRequests());
        }
        MvcResult blocked = attemptLogin(userB, PASSWORD, ip)
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists("Retry-After"))
                .andExpect(jsonPath("$.code").value("LOGIN_LOCKED"))
                .andReturn();
        int retryAfter = Integer.parseInt(blocked.getResponse().getHeader("Retry-After"));
        System.out.println("ip-threshold measured userFailures=" + userMax
                + " ipFailures=" + ipMax
                + " otherUserAfterUserLimit=" + otherUser.getResponse().getStatus()
                + " otherUserAfterIpLimit=" + blocked.getResponse().getStatus()
                + " retryAfter=" + retryAfter);
        assertThat(retryAfter).isBetween(14 * 60, (int) protection.window().toSeconds());
    }

    private org.springframework.test.web.servlet.ResultActions attemptLogin(String username, String password, String ip)
            throws Exception {
        return mockMvc.perform(post("/api/v1/auth/login")
                .with(request -> {
                    request.setRemoteAddr(ip);
                    return request;
                })
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("username", username, "password", password))));
    }

    private static String ip(String suffix, int host) {
        int octet = Math.floorMod(suffix.hashCode(), 200) + 20;
        return "10.8." + octet + "." + host;
    }

    private double total(String name) {
        return meters.find(name).counters().stream().mapToDouble(Counter::count).sum();
    }
}
