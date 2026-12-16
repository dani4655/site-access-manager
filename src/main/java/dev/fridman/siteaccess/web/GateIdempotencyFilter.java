package dev.fridman.siteaccess.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.fridman.siteaccess.service.GateIdempotencyStore;
import dev.fridman.siteaccess.service.GateIdempotencyStore.Decision;
import dev.fridman.siteaccess.service.ProtectionMetrics;
import dev.fridman.siteaccess.service.RedisFailures;
import dev.fridman.siteaccess.web.error.ApiErrors;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.ContentCachingResponseWrapper;

/**
 * Optional Idempotency-Key on gate check-in and check-out.
 * A missing header leaves the request on the existing path and does not call Redis.
 * If Redis cannot be reached, the gate still runs: a duplicate admission is preferred to a stuck door.
 */
@Slf4j
@Component
@Order(Ordered.LOWEST_PRECEDENCE)
public class GateIdempotencyFilter extends OncePerRequestFilter {

    public static final String HEADER = "Idempotency-Key";
    static final int MAX_KEY_LENGTH = 255;

    private static final String CHECK_IN = "/api/v1/gates/check-in";
    private static final String CHECK_OUT = "/api/v1/gates/check-out";

    private final GateIdempotencyStore store;
    private final ProtectionMetrics metrics;
    private final ObjectMapper json;

    public GateIdempotencyFilter(GateIdempotencyStore store, ProtectionMetrics metrics, ObjectMapper json) {
        this.store = store;
        this.metrics = metrics;
        this.json = json;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        if (!"POST".equalsIgnoreCase(request.getMethod())) {
            return true;
        }
        String path = path(request);
        return !CHECK_IN.equals(path) && !CHECK_OUT.equals(path);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String header = request.getHeader(HEADER);
        if (header == null) {
            chain.doFilter(request, response);
            return;
        }
        String key = header.trim();
        String path = path(request);
        if (!isValidKey(key)) {
            writeProblem(
                    response,
                    400,
                    "Bad request",
                    "IDEMPOTENCY_KEY_INVALID: Idempotency-Key must be 1 to 255 visible ASCII characters",
                    "IDEMPOTENCY_KEY_INVALID",
                    "Idempotency-Key must be 1 to 255 visible ASCII characters",
                    path);
            return;
        }
        String operation = CHECK_OUT.equals(path) ? "check-out" : "check-in";
        byte[] body = request.getInputStream().readAllBytes();
        CachedBodyRequest wrapped = new CachedBodyRequest(request, body);
        Decision decision;
        try {
            decision = store.begin(operation, key, body);
        } catch (RuntimeException exception) {
            if (!RedisFailures.isRedis(exception)) {
                throw exception;
            }
            // The cache is down. Admit or refuse from the database, and count the fallback.
            log.warn("Redis unavailable; {} will proceed without idempotency", path, exception);
            metrics.redisFallback(operation);
            chain.doFilter(wrapped, response);
            return;
        }
        switch (decision) {
            case Decision.Replay replay -> {
                metrics.replay(operation);
                writeReplay(response, replay);
            }
            case Decision.Reject reject -> writeReject(response, reject, path);
            case Decision.Proceed proceed -> runClaimed(wrapped, response, chain, operation, proceed);
        }
    }

    private void runClaimed(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain chain,
            String operation,
            Decision.Proceed proceed) throws ServletException, IOException {
        ContentCachingResponseWrapper caching = new ContentCachingResponseWrapper(response);
        try {
            chain.doFilter(request, caching);
            try {
                int status = caching.getStatus();
                if (status == 401 || status == 403 || status >= 500) {
                    store.abort(proceed.redisKey(), proceed.hash());
                } else {
                    store.complete(
                            proceed.redisKey(),
                            proceed.hash(),
                            caching.getStatus(),
                            caching.getContentType(),
                            caching.getContentAsByteArray());
                }
            } catch (RuntimeException exception) {
                if (!RedisFailures.isRedis(exception)) {
                    throw exception;
                }
                log.warn("Redis unavailable while storing the {} idempotency response", operation, exception);
                metrics.redisFallback(operation);
            }
        } catch (RuntimeException | ServletException | IOException exception) {
            releaseQuietly(operation, proceed);
            throw exception;
        } finally {
            caching.copyBodyToResponse();
        }
    }

    private void releaseQuietly(String operation, Decision.Proceed proceed) {
        try {
            store.abort(proceed.redisKey(), proceed.hash());
        } catch (RuntimeException exception) {
            if (!RedisFailures.isRedis(exception)) {
                log.warn("Could not release idempotency claim for {}", operation, exception);
                return;
            }
            log.warn("Redis unavailable while releasing the {} idempotency claim", operation, exception);
            metrics.redisFallback(operation);
        }
    }

    private void writeReplay(HttpServletResponse response, Decision.Replay replay) throws IOException {
        response.setStatus(replay.status());
        if (replay.contentType() != null && !replay.contentType().isBlank()) {
            response.setContentType(replay.contentType());
        } else {
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        }
        byte[] body = replay.body() == null ? new byte[0] : replay.body();
        response.setContentLength(body.length);
        response.getOutputStream().write(body);
    }

    private void writeReject(HttpServletResponse response, Decision.Reject reject, String path) throws IOException {
        if (reject.status() == 503) {
            response.setHeader(HttpHeaders.RETRY_AFTER, "1");
        }
        String title = reject.status() == 422 ? "Business rule violation" : "Request in progress";
        String detail = reject.code() + ": " + reject.detail();
        writeProblem(response, reject.status(), title, detail, reject.code(), reject.detail(), path);
    }

    private void writeProblem(
            HttpServletResponse response,
            int status,
            String title,
            String detail,
            String code,
            String message,
            String path) throws IOException {
        if (response.isCommitted()) {
            return;
        }
        ProblemDetail problem = ApiErrors.of(status, title, detail, path);
        problem.setProperty("blockers", List.of(Map.of("code", code, "message", message)));
        response.setStatus(status);
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        json.writeValue(response.getOutputStream(), problem);
    }

    static boolean isValidKey(String key) {
        if (key == null || key.isEmpty() || key.length() > MAX_KEY_LENGTH) {
            return false;
        }
        for (int i = 0; i < key.length(); i++) {
            char ch = key.charAt(i);
            if (ch < 0x21 || ch > 0x7E) {
                return false;
            }
        }
        return true;
    }

    private static String path(HttpServletRequest request) {
        String uri = request.getRequestURI();
        String context = request.getContextPath();
        if (context != null && !context.isEmpty() && uri.startsWith(context)) {
            return uri.substring(context.length());
        }
        return uri;
    }
}
