package dev.fridman.siteaccess.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import dev.fridman.siteaccess.support.AbstractIntegrationTest;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.MediaType;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class MusterSseTest extends AbstractIntegrationTest {

    @LocalServerPort
    private int port;

    @Test
    void streamSendsSnapshotThenCommittedCheckOffAndClosure() throws Exception {
        World world = newWorld();
        long visitorId = admit(world, "Stream");
        JsonNode muster = postJson(world.managerToken, "/api/v1/sites/" + world.siteId + "/musters",
                Map.of("reason", "SSE drill"), status().isCreated());
        long musterId = muster.get("id").asLong();

        HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + port + "/api/v1/sites/" + world.siteId + "/musters/" + musterId + "/stream"))
                .header("Authorization", "Bearer " + world.guardToken)
                .header("Accept", MediaType.TEXT_EVENT_STREAM_VALUE)
                .GET()
                .build();
        HttpResponse<java.io.InputStream> response = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.headers().firstValue("Content-Type").orElse("")).contains("text/event-stream");

        List<SseEvent> events = new CopyOnWriteArrayList<>();
        CountDownLatch snapshot = new CountDownLatch(1);
        CountDownLatch update = new CountDownLatch(1);
        CountDownLatch closed = new CountDownLatch(1);
        Thread reader = new Thread(() -> readEvents(response, events, snapshot, update, closed), "muster-sse-reader");
        reader.setDaemon(true);
        reader.start();

        assertThat(snapshot.await(15, TimeUnit.SECONDS)).isTrue();
        SseEvent first = events.stream().filter(event -> "snapshot".equals(event.name)).findFirst().orElseThrow();
        JsonNode snapshotBody = json.readTree(first.data);
        assertThat(snapshotBody.get("id").asLong()).isEqualTo(musterId);
        assertThat(snapshotBody.get("summary").get("missing").asLong()).isEqualTo(1);

        postJson(world.guardToken, "/api/v1/sites/" + world.siteId + "/musters/" + musterId + "/check-off", Map.of(
                "personId", visitorId,
                "status", "ACCOUNTED_FOR",
                "musterPoint", "Assembly North"), status().isOk());
        assertThat(update.await(15, TimeUnit.SECONDS)).isTrue();
        SseEvent roll = events.stream().filter(event -> "roll-update".equals(event.name)).findFirst().orElseThrow();
        JsonNode rollBody = json.readTree(roll.data);
        assertThat(rollBody.get("personId").asLong()).isEqualTo(visitorId);
        assertThat(rollBody.get("status").asText()).isEqualTo("ACCOUNTED_FOR");

        postJson(world.managerToken, "/api/v1/sites/" + world.siteId + "/musters/" + musterId + "/close",
                Map.of(), status().isOk());
        assertThat(closed.await(15, TimeUnit.SECONDS)).isTrue();
        SseEvent closedEvent = events.stream().filter(event -> "muster-closed".equals(event.name)).findFirst().orElseThrow();
        JsonNode closedBody = json.readTree(closedEvent.data);
        assertThat(closedBody.get("status").asText()).isEqualTo("CLOSED");
        assertThat(closedBody.get("compliance").get("accountedCount").asLong()).isEqualTo(1);
        reader.join(5_000);
    }

    private void readEvents(
            HttpResponse<java.io.InputStream> response,
            List<SseEvent> events,
            CountDownLatch snapshot,
            CountDownLatch update,
            CountDownLatch closed) {
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(response.body(), StandardCharsets.UTF_8))) {
            String name = null;
            StringBuilder data = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.startsWith("event:")) {
                    name = line.substring("event:".length()).trim();
                } else if (line.startsWith("data:")) {
                    if (!data.isEmpty()) {
                        data.append('\n');
                    }
                    data.append(line.substring("data:".length()).trim());
                } else if (line.isEmpty() && name != null) {
                    events.add(new SseEvent(name, data.toString()));
                    if ("snapshot".equals(name)) {
                        snapshot.countDown();
                    } else if ("roll-update".equals(name)) {
                        update.countDown();
                    } else if ("muster-closed".equals(name)) {
                        closed.countDown();
                    }
                    name = null;
                    data.setLength(0);
                }
            }
        } catch (Exception ignored) {
            // The stream ends when the muster closes or the test finishes.
        }
    }

    private long admit(World world, String name) throws Exception {
        long visitorId = visitor(world, name);
        train(world.managerToken, visitorId, "SITE_INDUCTION", LocalDate.now().plusDays(20));
        var permit = requestPermit(world.hostToken, world, visitorId, List.of(world.productionId),
                Instant.now().plus(6, ChronoUnit.HOURS));
        postJson(world.managerToken, "/api/v1/permits/" + permit.get("id").asLong() + "/approve",
                Map.of("note", "Ready"), status().isOk());
        postJson(world.guardToken, "/api/v1/gates/check-in", Map.of(
                "permitReference", permit.get("reference").asText(),
                "gateName", "Gate A",
                "zoneId", world.productionId), status().isOk());
        return visitorId;
    }

    private record SseEvent(String name, String data) {
    }
}
