package dev.fridman.siteaccess.tracing;

import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.propagation.Propagator;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * Capture, restore, and inject W3C trace context.
 *
 * <p>The outbox row stores the context from the request that committed the
 * event. The relay restores that context on its own thread before it publishes.
 */
@Component
public class TraceContext {

    public static final String TRACEPARENT = "traceparent";
    public static final String TRACESTATE = "tracestate";

    private static final Pattern TRACEPARENT_PATTERN =
            Pattern.compile("^[0-9a-f]{2}-[0-9a-f]{32}-[0-9a-f]{16}-[0-9a-f]{2}$");

    private final Tracer tracer;
    private final Propagator propagator;

    public TraceContext(Tracer tracer, Propagator propagator) {
        this.tracer = tracer;
        this.propagator = propagator;
    }

    public Captured capture() {
        io.micrometer.tracing.TraceContext current = tracer.currentTraceContext().context();
        if (current == null) {
            return Captured.empty();
        }
        Map<String, String> carrier = new LinkedHashMap<>();
        propagator.inject(current, carrier, Map::put);
        return Captured.from(carrier);
    }

    public Scope restore(String traceparent, String tracestate) {
        Map<String, String> carrier = carrier(traceparent, tracestate);
        if (carrier.isEmpty()) {
            return Scope.noop();
        }
        Span span = propagator.extract(carrier, Map::get).name("trace.continue").start();
        return new Scope(span, tracer.withSpan(span));
    }

    public void inject(Map<String, String> carrier) {
        io.micrometer.tracing.TraceContext current = tracer.currentTraceContext().context();
        if (current == null) {
            return;
        }
        propagator.inject(current, carrier, Map::put);
    }

    private static Map<String, String> carrier(String traceparent, String tracestate) {
        String normalized = normalize(traceparent);
        if (normalized == null) {
            return Map.of();
        }
        Map<String, String> carrier = new LinkedHashMap<>();
        carrier.put(TRACEPARENT, normalized);
        if (tracestate != null && !tracestate.isBlank()) {
            carrier.put(TRACESTATE, tracestate.trim());
        }
        return carrier;
    }

    static String normalize(String traceparent) {
        if (traceparent == null) {
            return null;
        }
        String value = traceparent.trim().toLowerCase(Locale.ROOT);
        if (!TRACEPARENT_PATTERN.matcher(value).matches()) {
            return null;
        }
        if (value.startsWith("ff-") || value.contains("-00000000000000000000000000000000-")) {
            return null;
        }
        return value;
    }

    public record Captured(String traceparent, String tracestate) {
        static Captured empty() {
            return new Captured(null, null);
        }

        static Captured from(Map<String, String> carrier) {
            String parent = normalize(carrier.get(TRACEPARENT));
            if (parent == null) {
                return empty();
            }
            String state = carrier.get(TRACESTATE);
            return new Captured(parent, state == null || state.isBlank() ? null : state);
        }

        public boolean present() {
            return traceparent != null;
        }
    }

    public static final class Scope implements AutoCloseable {
        private final Span span;
        private final Tracer.SpanInScope scope;

        private Scope(Span span, Tracer.SpanInScope scope) {
            this.span = span;
            this.scope = scope;
        }

        static Scope noop() {
            return new Scope(null, null);
        }

        @Override
        public void close() {
            if (scope != null) {
                scope.close();
            }
            if (span != null) {
                span.end();
            }
        }
    }
}
