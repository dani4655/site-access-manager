package dev.fridman.siteaccess.outbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import dev.fridman.siteaccess.domain.GateEventType;
import dev.fridman.siteaccess.repository.GateEventRepository;
import dev.fridman.siteaccess.service.GateService;
import dev.fridman.siteaccess.support.AbstractIntegrationTest;
import dev.fridman.siteaccess.web.dto.GateDtos.CheckInRequest;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.errors.TopicExistsException;
import org.apache.kafka.common.header.Header;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.utility.DockerImageName;

class OutboxRelayIntegrationTest extends AbstractIntegrationTest {

    @SuppressWarnings("resource")
    static final KafkaContainer KAFKA = new KafkaContainer(DockerImageName.parse("apache/kafka-native:3.8.1"));

    static {
        KAFKA.start();
    }

    @DynamicPropertySource
    static void kafka(DynamicPropertyRegistry registry) {
        registry.add("app.kafka.enabled", () -> "true");
        registry.add("app.kafka.bootstrap-servers", KAFKA::getBootstrapServers);
        registry.add("app.outbox.retry-min-ms", () -> "0");
        registry.add("app.outbox.retry-max-ms", () -> "0");
    }

    @BeforeAll
    static void createTopics() throws Exception {
        try (AdminClient admin = AdminClient.create(Map.of(
                AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers()))) {
            try {
                admin.createTopics(List.of(
                                new NewTopic(EventTopics.GATE_EVENTS, 3, (short) 1),
                                new NewTopic(EventTopics.PERMIT_EVENTS, 3, (short) 1),
                                new NewTopic(EventTopics.MUSTER_EVENTS, 3, (short) 1)))
                        .all()
                        .get(30, TimeUnit.SECONDS);
            } catch (ExecutionException exception) {
                if (!(exception.getCause() instanceof TopicExistsException)) {
                    throw exception;
                }
            }
        }
    }

    @Autowired
    OutboxRelay relay;

    @Autowired
    OutboxEventRepository outbox;

    @Autowired
    GateEventRepository gateEvents;

    @Autowired
    GateService gateService;

    @Autowired
    PlatformTransactionManager transactionManager;

    @MockitoSpyBean
    KafkaOutboxPublisher publisher;

    @BeforeEach
    void resetPublisher() {
        reset(publisher);
    }

    @Test
    void committedGateEventArrivesOnTheTopic() throws Exception {
        drainUntilQuiet();
        World world = newWorld();
        long visitorId = visitor(world, "Mara");
        train(world.managerToken, visitorId, "SITE_INDUCTION", LocalDate.now().plusDays(30));
        JsonNode permit = requestPermit(
                world.hostToken,
                world,
                visitorId,
                List.of(world.productionId),
                Instant.now().plus(6, ChronoUnit.HOURS));
        postJson(world.managerToken, "/api/v1/permits/" + permit.get("id").asLong() + "/approve",
                Map.of("note", "Ready for the gate"), status().isOk());
        postJson(world.guardToken, "/api/v1/gates/check-in", Map.of(
                "permitReference", permit.get("reference").asString(),
                "gateName", "Gate A",
                "zoneId", world.productionId), status().isOk());
        postJson(world.guardToken, "/api/v1/gates/check-in", Map.of(
                "permitReference", permit.get("reference").asString(),
                "gateName", "Gate A",
                "zoneId", world.productionId), status().isOk());

        String key = Long.toString(visitorId);
        assertThat(outbox.countByStatus(OutboxStatus.PENDING)).isEqualTo(4);
        assertThat(metric("outbox.pending")).isEqualTo(4d);
        assertThat(metric("outbox.lag")).isGreaterThanOrEqualTo(0d);

        drainUntilQuiet();

        assertThat(outbox.countByStatus(OutboxStatus.PENDING)).isZero();
        assertThat(metric("outbox.pending")).isZero();
        assertThat(metric("outbox.lag")).isZero();

        List<ConsumerRecord<String, String>> gate = recordsFor(EventTopics.GATE_EVENTS, key, 2, Duration.ofSeconds(20));
        assertThat(eventTypes(gate)).containsExactly(SiteEventPayload.GATE_ENTRY, SiteEventPayload.GATE_DENIED);
        JsonNode entry = json.readTree(gate.get(0).value());
        assertThat(entry.get("schemaVersion").asInt()).isEqualTo(1);
        assertThat(entry.get("result").asString()).isEqualTo("granted");
        assertThat(entry.get("siteZone").asString()).isEqualTo("PRODUCTION");
        assertThat(entry.get("readerId").asString()).isEqualTo("Gate A");
        assertThat(entry.get("personRef").asString()).isEqualTo(key);
        assertThat(entry.get("personType").asString()).isEqualTo("visitor");
        assertThat(entry.get("zoneSensitivity").asString()).isEqualTo("medium");
        assertThat(entry.get("reason").isNull()).isTrue();
        assertThat(entry.get("occurredAt").asString()).isNotBlank();
        assertThat(header(gate.get(0))).isEqualTo(entry.get("eventId").asString());
        assertThat(gate.get(0).key()).isEqualTo(key);

        JsonNode denied = json.readTree(gate.get(1).value());
        assertThat(denied.get("result").asString()).isEqualTo("denied");
        assertThat(denied.get("reason").asString()).isEqualTo("ALREADY_ON_SITE");
        assertThat(header(gate.get(1))).isEqualTo(denied.get("eventId").asString());

        List<ConsumerRecord<String, String>> permits = recordsFor(
                EventTopics.PERMIT_EVENTS, key, 2, Duration.ofSeconds(20));
        assertThat(eventTypes(permits)).containsExactly(
                SiteEventPayload.PERMIT_REQUESTED, SiteEventPayload.PERMIT_APPROVED);
        JsonNode approved = json.readTree(permits.get(1).value());
        assertThat(approved.get("result").asString()).isEqualTo("approved");
        assertThat(approved.get("readerId").isNull()).isTrue();
        assertThat(approved.get("reason").asString()).isEqualTo("Ready for the gate");
        assertThat(header(permits.get(1))).isEqualTo(approved.get("eventId").asString());
    }

    @Test
    void rolledBackCheckInPublishesNothing() throws Exception {
        drainUntilQuiet();
        World world = newWorld();
        long visitorId = visitor(world, "Rae");
        train(world.managerToken, visitorId, "SITE_INDUCTION", LocalDate.now().plusDays(30));
        JsonNode permit = requestPermit(
                world.hostToken,
                world,
                visitorId,
                List.of(world.productionId),
                Instant.now().plus(6, ChronoUnit.HOURS));
        postJson(world.managerToken, "/api/v1/permits/" + permit.get("id").asLong() + "/approve",
                Map.of("note", "Ready for the gate"), status().isOk());
        drainUntilQuiet();

        String key = Long.toString(visitorId);
        CheckInRequest request = new CheckInRequest(permit.get("reference").asString(), "Gate A", world.productionId, null);
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                "guard-" + world.suffix,
                "n/a",
                List.of(new SimpleGrantedAuthority("ROLE_GUARD"))));
        try {
            TransactionTemplate template = new TransactionTemplate(transactionManager);
            assertThatThrownBy(() -> template.executeWithoutResult(status -> {
                gateService.checkIn(request);
                throw new IllegalStateException("simulated rollback");
            })).isInstanceOf(IllegalStateException.class).hasMessageContaining("simulated rollback");
        } finally {
            SecurityContextHolder.clearContext();
        }

        assertThat(gateEvents.findFirstBySite_IdAndPerson_IdAndEventTypeInOrderByOccurredAtDescIdDesc(
                world.siteId,
                visitorId,
                List.of(GateEventType.CHECK_IN, GateEventType.CHECK_OUT, GateEventType.DENIED))).isEmpty();
        assertThat(outbox.findByMessageKeyOrderByIdAsc(key))
                .noneMatch(row -> EventTopics.GATE_EVENTS.equals(row.getTopic()))
                .allMatch(row -> row.getStatus() == OutboxStatus.SENT);

        drainUntilQuiet();
        assertThat(recordsFor(EventTopics.GATE_EVENTS, key, 0, Duration.ofSeconds(4))).isEmpty();
    }

    @Test
    void concurrentRelaysPublishEachPendingRowOnce() throws Exception {
        drainUntilQuiet();
        World world = newWorld();
        long visitorId = visitor(world, "Twin");
        train(world.managerToken, visitorId, "SITE_INDUCTION", LocalDate.now().plusDays(30));
        JsonNode permit = requestPermit(
                world.hostToken,
                world,
                visitorId,
                List.of(world.productionId),
                Instant.now().plus(6, ChronoUnit.HOURS));
        postJson(world.managerToken, "/api/v1/permits/" + permit.get("id").asLong() + "/approve",
                Map.of("note", "Ready for the gate"), status().isOk());
        postJson(world.guardToken, "/api/v1/gates/check-in", Map.of(
                "permitReference", permit.get("reference").asString(),
                "gateName", "Gate A",
                "zoneId", world.productionId), status().isOk());

        String key = Long.toString(visitorId);
        List<OutboxEvent> pending = outbox.findByMessageKeyOrderByIdAsc(key).stream()
                .filter(row -> row.getStatus() == OutboxStatus.PENDING)
                .toList();
        assertThat(pending).isNotEmpty();

        AtomicInteger publishes = new AtomicInteger();
        org.mockito.Mockito.doAnswer(invocation -> {
            publishes.incrementAndGet();
            return invocation.callRealMethod();
        }).when(publisher).publish(any());

        ExecutorService pool = Executors.newFixedThreadPool(2);
        CyclicBarrier barrier = new CyclicBarrier(2);
        try {
            List<Future<Integer>> tasks = List.of(
                    pool.submit(() -> drainFromReplica(barrier)),
                    pool.submit(() -> drainFromReplica(barrier)));
            int sent = 0;
            for (Future<Integer> task : tasks) {
                sent += task.get(60, TimeUnit.SECONDS);
            }
            System.out.println("OUTBOX_CONCURRENT_RESULT sent=" + sent
                    + " publishes=" + publishes.get()
                    + " pendingBefore=" + pending.size());
            assertThat(outbox.findByMessageKeyOrderByIdAsc(key))
                    .allMatch(row -> row.getStatus() == OutboxStatus.SENT);
            List<ConsumerRecord<String, String>> gate = recordsFor(
                    EventTopics.GATE_EVENTS, key, 1, Duration.ofSeconds(20));
            assertThat(gate).hasSize(1);
            List<ConsumerRecord<String, String>> permits = recordsFor(
                    EventTopics.PERMIT_EVENTS, key, 2, Duration.ofSeconds(20));
            assertThat(eventTypes(permits)).containsExactly(
                    SiteEventPayload.PERMIT_REQUESTED, SiteEventPayload.PERMIT_APPROVED);
        } finally {
            pool.shutdownNow();
        }
    }

    private int drainFromReplica(CyclicBarrier barrier) throws Exception {
        barrier.await(30, TimeUnit.SECONDS);
        int sent = 0;
        for (int attempt = 0; attempt < 20; attempt++) {
            sent += relay.drain();
            if (outbox.countByStatus(OutboxStatus.PENDING) == 0) {
                return sent;
            }
        }
        return sent;
    }

    @Test
    void publishFailureIsRetriedWithoutLosingTheEvent() throws Exception {
        drainUntilQuiet();
        World world = newWorld();
        long visitorId = visitor(world, "Ivo");
        train(world.managerToken, visitorId, "SITE_INDUCTION", LocalDate.now().plusDays(30));
        JsonNode permit = requestPermit(
                world.hostToken,
                world,
                visitorId,
                List.of(world.productionId),
                Instant.now().plus(6, ChronoUnit.HOURS));
        postJson(world.managerToken, "/api/v1/permits/" + permit.get("id").asLong() + "/approve",
                Map.of("note", "Ready for the gate"), status().isOk());
        drainUntilQuiet();

        postJson(world.guardToken, "/api/v1/gates/check-in", Map.of(
                "permitReference", permit.get("reference").asString(),
                "gateName", "Gate A",
                "zoneId", world.productionId), status().isOk());

        String key = Long.toString(visitorId);
        OutboxEvent pending = outbox.findFirstByMessageKeyOrderByIdDesc(key).orElseThrow();
        assertThat(pending.getStatus()).isEqualTo(OutboxStatus.PENDING);
        assertThat(pending.getTopic()).isEqualTo(EventTopics.GATE_EVENTS);
        UUID eventId = pending.getEventId();

        doThrow(new IllegalStateException("simulated broker failure"))
                .doCallRealMethod()
                .when(publisher)
                .publish(any());

        assertThat(relay.drain()).isZero();

        OutboxEvent waiting = outbox.findFirstByMessageKeyOrderByIdDesc(key).orElseThrow();
        assertThat(waiting.getId()).isEqualTo(pending.getId());
        assertThat(waiting.getEventId()).isEqualTo(eventId);
        assertThat(waiting.getStatus()).isEqualTo(OutboxStatus.PENDING);
        assertThat(waiting.getAttempts()).isEqualTo(1);
        assertThat(waiting.getSentAt()).isNull();
        assertThat(waiting.getLastError()).contains("simulated broker failure");
        assertThat(json.readTree(waiting.getPayload()).get("eventId").asString()).isEqualTo(eventId.toString());

        drainUntilQuiet();

        OutboxEvent sent = outbox.findFirstByMessageKeyOrderByIdDesc(key).orElseThrow();
        assertThat(sent.getStatus()).isEqualTo(OutboxStatus.SENT);
        assertThat(sent.getEventId()).isEqualTo(eventId);
        assertThat(sent.getSentAt()).isNotNull();

        List<ConsumerRecord<String, String>> records = recordsFor(EventTopics.GATE_EVENTS, key, 1, Duration.ofSeconds(20));
        assertThat(records).hasSize(1);
        assertThat(header(records.getFirst())).isEqualTo(eventId.toString());
        assertThat(json.readTree(records.getFirst().value()).get("eventId").asString()).isEqualTo(eventId.toString());
        assertThat(json.readTree(records.getFirst().value()).get("eventType").asString()).isEqualTo(SiteEventPayload.GATE_ENTRY);
    }

    private double metric(String name) throws Exception {
        String body = mockMvc.perform(get("/actuator/metrics/" + name))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
        return json.readTree(body).get("measurements").get(0).get("value").asDouble();
    }

    private void drainUntilQuiet() {
        // Shared Testcontainers Postgres keeps PENDING rows from earlier classes.
        // Each drain publishes at most one batch (50), and muster snapshot tests
        // can leave well over 8 batches behind when Kafka is disabled there.
        int idle = 0;
        for (int attempt = 0; attempt < 500; attempt++) {
            int sent = relay.drain();
            if (outbox.countByStatus(OutboxStatus.PENDING) == 0) {
                return;
            }
            if (sent == 0) {
                idle++;
                if (idle >= 3) {
                    break;
                }
            } else {
                idle = 0;
            }
        }
        String pending = outbox.findAll().stream()
                .filter(row -> row.getStatus() == OutboxStatus.PENDING)
                .map(row -> row.getEventId() + " attempts=" + row.getAttempts() + " error=" + row.getLastError())
                .reduce((left, right) -> left + "; " + right)
                .orElse("none");
        throw new AssertionError("Outbox still pending: " + pending);
    }

    private static List<String> eventTypes(List<ConsumerRecord<String, String>> records) throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        List<String> types = new ArrayList<>();
        for (ConsumerRecord<String, String> record : records) {
            types.add(mapper.readTree(record.value()).get("eventType").asString());
        }
        return types;
    }

    private static String header(ConsumerRecord<String, String> record) {
        Header header = record.headers().lastHeader(EventHeaders.EVENT_ID);
        assertThat(header).isNotNull();
        return new String(header.value(), StandardCharsets.UTF_8);
    }

    private List<ConsumerRecord<String, String>> recordsFor(String topic, String key, int atLeast, Duration timeout) {
        Properties props = new Properties();
        props.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers());
        props.put(ConsumerConfig.GROUP_ID_CONFIG, "outbox-it-" + UUID.randomUUID());
        props.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        props.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        props.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        props.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, "false");
        List<ConsumerRecord<String, String>> matched = new ArrayList<>();
        try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(props)) {
            consumer.subscribe(List.of(topic));
            long deadline = System.nanoTime() + timeout.toNanos();
            while (System.nanoTime() < deadline) {
                for (ConsumerRecord<String, String> record : consumer.poll(Duration.ofMillis(250))) {
                    if (key.equals(record.key())) {
                        matched.add(record);
                    }
                }
                if (atLeast > 0 && matched.size() >= atLeast) {
                    long extra = System.nanoTime() + Duration.ofSeconds(2).toNanos();
                    while (System.nanoTime() < extra) {
                        for (ConsumerRecord<String, String> record : consumer.poll(Duration.ofMillis(200))) {
                            if (key.equals(record.key())) {
                                matched.add(record);
                            }
                        }
                    }
                    break;
                }
            }
        }
        matched.sort(Comparator.comparingLong(ConsumerRecord::offset));
        return matched;
    }
}
