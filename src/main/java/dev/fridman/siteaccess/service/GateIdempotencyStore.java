package dev.fridman.siteaccess.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.fridman.siteaccess.config.IdempotencyProperties;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.HexFormat;
import org.springframework.data.redis.RedisSystemException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/**
 * Claims an Idempotency-Key with SET NX, then stores the response for {@code app.idempotency.ttl}.
 * The loser of two concurrent claims waits for the stored response instead of writing a second gate event.
 */
@Component
public class GateIdempotencyStore {

    private static final int MAX_SPINS = 500;

    private final StringRedisTemplate redis;
    private final ObjectMapper json;
    private final IdempotencyProperties properties;

    public GateIdempotencyStore(StringRedisTemplate redis, ObjectMapper json, IdempotencyProperties properties) {
        this.redis = redis;
        this.json = json;
        this.properties = properties;
    }

    public Decision begin(String operation, String idempotencyKey, byte[] body) {
        String hash = sha256(body == null ? new byte[0] : body);
        String redisKey = redisKey(operation, idempotencyKey);
        long deadline = System.nanoTime() + properties.getWait().toNanos();
        int spins = 0;
        while (spins < MAX_SPINS) {
            spins++;
            Boolean claimed = redis.opsForValue().setIfAbsent(redisKey, pending(hash), properties.getTtl());
            if (claimed == null) {
                throw new RedisSystemException("SET NX returned no result for " + operation, new IllegalStateException("empty"));
            }
            if (claimed) {
                return new Decision.Proceed(redisKey, hash);
            }
            String raw = redis.opsForValue().get(redisKey);
            if (raw == null) {
                continue;
            }
            Stored stored = read(raw);
            if (!hash.equals(stored.hash())) {
                return new Decision.Reject(
                        422,
                        "IDEMPOTENCY_KEY_REUSED",
                        "This Idempotency-Key was already used with a different request body");
            }
            if (!stored.pending()) {
                return new Decision.Replay(stored.status() == null ? 200 : stored.status(), stored.contentType(), decode(stored.body()));
            }
            if (System.nanoTime() >= deadline) {
                break;
            }
            sleepBriefly();
        }
        return new Decision.Reject(
                503,
                "IDEMPOTENCY_IN_PROGRESS",
                "A request with this Idempotency-Key is still running");
    }

    public void complete(String redisKey, String hash, int status, String contentType, byte[] responseBody) {
        byte[] body = responseBody == null ? new byte[0] : responseBody;
        Stored stored = new Stored(hash, false, status, contentType, Base64.getEncoder().encodeToString(body));
        redis.opsForValue().set(redisKey, write(stored), properties.getTtl());
    }

    public void abort(String redisKey, String hash) {
        String raw = redis.opsForValue().get(redisKey);
        if (raw == null) {
            return;
        }
        Stored stored = read(raw);
        if (hash.equals(stored.hash())) {
            redis.delete(redisKey);
        }
    }

    private String pending(String hash) {
        return write(new Stored(hash, true, null, null, null));
    }

    private String write(Stored stored) {
        try {
            return json.writeValueAsString(stored);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Could not store an idempotency record", exception);
        }
    }

    private Stored read(String raw) {
        try {
            return json.readValue(raw, Stored.class);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Could not read an idempotency record", exception);
        }
    }

    private static byte[] decode(String body) {
        if (body == null || body.isEmpty()) {
            return new byte[0];
        }
        return Base64.getDecoder().decode(body);
    }

    private static void sleepBriefly() {
        try {
            Thread.sleep(25);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while waiting for an idempotent request", exception);
        }
    }

    static String redisKey(String operation, String idempotencyKey) {
        return "idempo:v1:" + operation + ":" + idempotencyKey;
    }

    private static String sha256(byte[] body) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(body);
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }

    public sealed interface Decision permits Decision.Proceed, Decision.Replay, Decision.Reject {

        record Proceed(String redisKey, String hash) implements Decision {
        }

        record Replay(int status, String contentType, byte[] body) implements Decision {
        }

        record Reject(int status, String code, String detail) implements Decision {
        }
    }

    private record Stored(String hash, boolean pending, Integer status, String contentType, String body) {
    }
}
