package dev.fridman.siteaccess.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.fridman.siteaccess.config.MusterProperties;
import dev.fridman.siteaccess.web.dto.MusterDtos.MusterResponse;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * In-process SSE fan-out for one JVM. A client is registered before the snapshot is read, so a
 * check-off that commits during connect is either in the snapshot or delivered as a later
 * {@code roll-update}. Events are published only after the database transaction commits.
 *
 * <p>Subscribers live in this process only. A second replica does not see these emitters.
 * Cross-pod fan-out would need Redis pub/sub or sticky sessions. The roll itself is in
 * PostgreSQL, so {@code GET} of the muster still works on any replica.
 */
@Component
public class MusterSseHub {

    public static final String SNAPSHOT = "snapshot";
    public static final String ROLL_UPDATE = "roll-update";
    public static final String MUSTER_CLOSED = "muster-closed";

    private static final Logger log = LoggerFactory.getLogger(MusterSseHub.class);

    private final ObjectMapper json;
    private final MusterProperties properties;
    private final Map<Long, CopyOnWriteArrayList<SseEmitter>> emitters = new ConcurrentHashMap<>();
    private final ScheduledExecutorService heartbeats;

    public MusterSseHub(ObjectMapper json, MusterProperties properties) {
        this.json = json;
        this.properties = properties;
        this.heartbeats = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "muster-sse-heartbeat");
            thread.setDaemon(true);
            return thread;
        });
        long periodMs = Math.max(properties.heartbeat().toMillis(), 1_000L);
        this.heartbeats.scheduleAtFixedRate(this::beat, periodMs, periodMs, TimeUnit.MILLISECONDS);
    }

    public SseEmitter subscribe(long musterId, Supplier<MusterResponse> snapshot) {
        SseEmitter emitter = new SseEmitter(properties.sseTimeout().toMillis());
        emitters.computeIfAbsent(musterId, key -> new CopyOnWriteArrayList<>()).add(emitter);
        Runnable cleanup = () -> remove(musterId, emitter);
        emitter.onTimeout(cleanup);
        emitter.onCompletion(cleanup);
        emitter.onError(error -> cleanup.run());
        try {
            MusterResponse current = snapshot.get();
            send(emitter, SNAPSHOT, current);
            if ("CLOSED".equals(current.status())) {
                complete(musterId, emitter);
            }
        } catch (RuntimeException | IOException exception) {
            emitter.completeWithError(exception);
            remove(musterId, emitter);
            throw exception instanceof RuntimeException runtime
                    ? runtime
                    : new IllegalStateException("Could not open muster stream", exception);
        }
        return emitter;
    }

    public void rollUpdate(long musterId, Object payload) {
        broadcast(musterId, ROLL_UPDATE, payload, false);
    }

    public void musterClosed(long musterId, Object payload) {
        broadcast(musterId, MUSTER_CLOSED, payload, true);
    }

    int subscriberCount(long musterId) {
        List<SseEmitter> list = emitters.get(musterId);
        return list == null ? 0 : list.size();
    }

    @PreDestroy
    void shutdown() {
        heartbeats.shutdownNow();
        emitters.values().forEach(list -> list.forEach(SseEmitter::complete));
        emitters.clear();
    }

    private void broadcast(long musterId, String event, Object payload, boolean completeAfter) {
        CopyOnWriteArrayList<SseEmitter> list = emitters.get(musterId);
        if (list == null) {
            return;
        }
        for (SseEmitter emitter : list) {
            try {
                send(emitter, event, payload);
                if (completeAfter) {
                    complete(musterId, emitter);
                }
            } catch (IOException | RuntimeException exception) {
                log.debug("Dropping muster SSE subscriber for muster {}: {}", musterId, exception.toString());
                emitter.completeWithError(exception);
                remove(musterId, emitter);
            }
        }
    }

    private void beat() {
        emitters.forEach((musterId, list) -> {
            for (SseEmitter emitter : list) {
                try {
                    emitter.send(SseEmitter.event().comment("heartbeat"));
                } catch (IOException | RuntimeException exception) {
                    emitter.completeWithError(exception);
                    remove(musterId, emitter);
                }
            }
        });
    }

    private void send(SseEmitter emitter, String event, Object payload) throws IOException {
        emitter.send(SseEmitter.event()
                .name(event)
                .data(write(payload), MediaType.APPLICATION_JSON));
    }

    private void complete(long musterId, SseEmitter emitter) {
        try {
            emitter.complete();
        } finally {
            remove(musterId, emitter);
        }
    }

    private void remove(long musterId, SseEmitter emitter) {
        CopyOnWriteArrayList<SseEmitter> list = emitters.get(musterId);
        if (list == null) {
            return;
        }
        list.remove(emitter);
        if (list.isEmpty()) {
            emitters.remove(musterId, list);
        }
    }

    private String write(Object payload) {
        try {
            return json.writeValueAsString(payload);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Could not serialize muster SSE payload", exception);
        }
    }
}
