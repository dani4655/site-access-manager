package dev.fridman.siteaccess.service;

import dev.fridman.siteaccess.config.LoginProtectionProperties;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

/**
 * Sliding-window failure counters with separate limits.
 * The username window locks that account (default 5 failures / 15 minutes).
 * The IP window is higher (default 20 / 15 minutes) so one mistyped password on a shared NAT address
 * does not lock every other account behind that address.
 * A window that is already locked does not gain new entries, so the lock is not extended by retries.
 * Failures against an already locked username still count toward the IP window until that window locks too.
 */
@Component
public class LoginRateLimiter {

    private static final DefaultRedisScript<String> INSPECT = new DefaultRedisScript<>(inspectScript(), String.class);
    private static final DefaultRedisScript<String> RECORD = new DefaultRedisScript<>(recordScript(), String.class);
    private static final DefaultRedisScript<String> RECORD_IP = new DefaultRedisScript<>(recordIpScript(), String.class);

    private final StringRedisTemplate redis;
    private final Clock clock;
    private final LoginProtectionProperties properties;

    public LoginRateLimiter(StringRedisTemplate redis, Clock clock, LoginProtectionProperties properties) {
        this.redis = redis;
        this.clock = clock;
        this.properties = properties;
    }

    public Optional<Lockout> currentLock(String username, String clientIp) {
        String raw = redis.execute(
                INSPECT,
                keys(username, clientIp),
                Long.toString(clock.millis()),
                Long.toString(properties.window().toMillis()),
                Integer.toString(properties.maxFailures()),
                Integer.toString(properties.maxIpFailures()));
        return lockOf(parse(raw));
    }

    public Optional<Lockout> recordFailure(String username, String clientIp) {
        String member = clock.millis() + ":" + UUID.randomUUID();
        String raw = redis.execute(
                RECORD,
                keys(username, clientIp),
                Long.toString(clock.millis()),
                Long.toString(properties.window().toMillis()),
                Integer.toString(properties.maxFailures()),
                Integer.toString(properties.maxIpFailures()),
                member,
                member);
        return lockOf(parse(raw));
    }

    /**
     * Counts one more failure against the client IP only. Used when the username is already locked,
     * so the account window does not grow, and the shared address still reaches its own limit.
     */
    public Optional<Lockout> recordIpFailure(String clientIp) {
        String raw = redis.execute(
                RECORD_IP,
                List.of(ipKey(clientIp)),
                Long.toString(clock.millis()),
                Long.toString(properties.window().toMillis()),
                Integer.toString(properties.maxIpFailures()),
                clock.millis() + ":" + UUID.randomUUID());
        return lockOf(parse(raw));
    }

    public void reset(String username, String clientIp) {
        redis.delete(keys(username, clientIp));
    }

    public record Lockout(String scope, long retryAfterSeconds) {
    }

    private List<String> keys(String username, String clientIp) {
        return List.of(userKey(username), ipKey(clientIp));
    }

    private Optional<Lockout> lockOf(Window[] windows) {
        return toLock(windows[0], windows[1]);
    }

    private Optional<Lockout> toLock(Window user, Window ip) {
        if (!user.locked() && !ip.locked()) {
            return Optional.empty();
        }
        String scope;
        if (user.locked() && ip.locked()) {
            scope = "username+ip";
        } else if (user.locked()) {
            scope = "username";
        } else {
            scope = "ip";
        }
        long retryAfter = 1;
        if (user.locked()) {
            retryAfter = Math.max(retryAfter, retryAfter(user.oldestMillis()));
        }
        if (ip.locked()) {
            retryAfter = Math.max(retryAfter, retryAfter(ip.oldestMillis()));
        }
        long cap = Math.max(1, properties.window().toSeconds());
        return Optional.of(new Lockout(scope, Math.min(retryAfter, cap)));
    }

    private long retryAfter(long oldestMillis) {
        if (oldestMillis <= 0) {
            return Math.max(1, properties.window().toSeconds());
        }
        long retryMs = oldestMillis + properties.window().toMillis() - clock.millis();
        if (retryMs <= 0) {
            return 1;
        }
        return (retryMs + 999) / 1000;
    }

    private static Window[] parse(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalStateException("Login limiter script returned an empty result");
        }
        String[] parts = raw.split("\\|");
        if (parts.length != 6) {
            throw new IllegalStateException("Login limiter script returned '" + raw + "'");
        }
        return new Window[] {
            new Window(asLong(parts[0]) == 1, asLong(parts[1])),
            new Window(asLong(parts[3]) == 1, asLong(parts[4]))
        };
    }

    private static long asLong(String value) {
        return (long) Double.parseDouble(value.trim());
    }

    private static String userKey(String username) {
        return "login:fail:{login}:user:" + sha256(username);
    }

    private static String ipKey(String clientIp) {
        return "login:fail:{login}:ip:" + sha256(clientIp);
    }

    private static String sha256(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private record Window(boolean locked, long oldestMillis) {
    }

    private static String inspectScript() {
        return """
                local function inspect(key, now_ms, window_ms, limit)
                  redis.call('ZREMRANGEBYSCORE', key, '-inf', now_ms - window_ms)
                  local count = redis.call('ZCARD', key)
                  if count >= limit then
                    local oldest = redis.call('ZRANGE', key, 0, 0, 'WITHSCORES')
                    local score = 0
                    if oldest ~= nil and oldest[2] ~= nil then
                      score = tonumber(oldest[2])
                    end
                    return 1, score, count
                  end
                  return 0, 0, count
                end
                local now_ms = tonumber(ARGV[1])
                local window_ms = tonumber(ARGV[2])
                local user_limit = tonumber(ARGV[3])
                local ip_limit = tonumber(ARGV[4])
                local u_locked, u_score, u_count = inspect(KEYS[1], now_ms, window_ms, user_limit)
                local i_locked, i_score, i_count = inspect(KEYS[2], now_ms, window_ms, ip_limit)
                return u_locked .. '|' .. u_score .. '|' .. u_count .. '|' .. i_locked .. '|' .. i_score .. '|' .. i_count
                """;
    }

    private static String recordScript() {
        return """
                local function inspect(key, now_ms, window_ms, limit)
                  redis.call('ZREMRANGEBYSCORE', key, '-inf', now_ms - window_ms)
                  local count = redis.call('ZCARD', key)
                  if count >= limit then
                    local oldest = redis.call('ZRANGE', key, 0, 0, 'WITHSCORES')
                    local score = 0
                    if oldest ~= nil and oldest[2] ~= nil then
                      score = tonumber(oldest[2])
                    end
                    return 1, score, count
                  end
                  return 0, 0, count
                end
                local function hit(key, now_ms, window_ms, limit, member)
                  local locked, score, count = inspect(key, now_ms, window_ms, limit)
                  if locked == 1 then
                    return locked, score, count
                  end
                  redis.call('ZADD', key, now_ms, member)
                  redis.call('PEXPIRE', key, window_ms)
                  count = count + 1
                  if count >= limit then
                    local oldest = redis.call('ZRANGE', key, 0, 0, 'WITHSCORES')
                    local oldest_score = now_ms
                    if oldest ~= nil and oldest[2] ~= nil then
                      oldest_score = tonumber(oldest[2])
                    end
                    return 1, oldest_score, count
                  end
                  return 0, 0, count
                end
                local now_ms = tonumber(ARGV[1])
                local window_ms = tonumber(ARGV[2])
                local user_limit = tonumber(ARGV[3])
                local ip_limit = tonumber(ARGV[4])
                local u_locked, u_score, u_count = hit(KEYS[1], now_ms, window_ms, user_limit, ARGV[5])
                local i_locked, i_score, i_count = hit(KEYS[2], now_ms, window_ms, ip_limit, ARGV[6])
                return u_locked .. '|' .. u_score .. '|' .. u_count .. '|' .. i_locked .. '|' .. i_score .. '|' .. i_count
                """;
    }

    private static String recordIpScript() {
        return """
                local function inspect(key, now_ms, window_ms, limit)
                  redis.call('ZREMRANGEBYSCORE', key, '-inf', now_ms - window_ms)
                  local count = redis.call('ZCARD', key)
                  if count >= limit then
                    local oldest = redis.call('ZRANGE', key, 0, 0, 'WITHSCORES')
                    local score = 0
                    if oldest ~= nil and oldest[2] ~= nil then
                      score = tonumber(oldest[2])
                    end
                    return 1, score, count
                  end
                  return 0, 0, count
                end
                local function hit(key, now_ms, window_ms, limit, member)
                  local locked, score, count = inspect(key, now_ms, window_ms, limit)
                  if locked == 1 then
                    return locked, score, count
                  end
                  redis.call('ZADD', key, now_ms, member)
                  redis.call('PEXPIRE', key, window_ms)
                  count = count + 1
                  if count >= limit then
                    local oldest = redis.call('ZRANGE', key, 0, 0, 'WITHSCORES')
                    local oldest_score = now_ms
                    if oldest ~= nil and oldest[2] ~= nil then
                      oldest_score = tonumber(oldest[2])
                    end
                    return 1, oldest_score, count
                  end
                  return 0, 0, count
                end
                local now_ms = tonumber(ARGV[1])
                local window_ms = tonumber(ARGV[2])
                local ip_limit = tonumber(ARGV[3])
                local locked, score, count = hit(KEYS[1], now_ms, window_ms, ip_limit, ARGV[4])
                return '0|0|0|' .. locked .. '|' .. score .. '|' .. count
                """;
    }
}
