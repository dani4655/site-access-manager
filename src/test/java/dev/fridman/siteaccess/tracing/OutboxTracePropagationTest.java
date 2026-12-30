package dev.fridman.siteaccess.tracing;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.otel.bridge.OtelCurrentTraceContext;
import io.micrometer.tracing.otel.bridge.OtelPropagator;
import io.micrometer.tracing.otel.bridge.OtelTracer;
import io.opentelemetry.api.trace.propagation.W3CTraceContextPropagator;
import io.opentelemetry.context.propagation.ContextPropagators;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class OutboxTracePropagationTest {

    private InMemorySpanExporter exporter;
    private SdkTracerProvider tracerProvider;
    private Tracer tracer;
    private TraceContext traces;

    @BeforeEach
    void setUp() {
        exporter = InMemorySpanExporter.create();
        tracerProvider = SdkTracerProvider.builder()
                .addSpanProcessor(SimpleSpanProcessor.create(exporter))
                .build();
        OpenTelemetrySdk sdk = OpenTelemetrySdk.builder()
                .setTracerProvider(tracerProvider)
                .setPropagators(ContextPropagators.create(W3CTraceContextPropagator.getInstance()))
                .build();
        OtelCurrentTraceContext current = new OtelCurrentTraceContext();
        tracer = new OtelTracer(sdk.getTracer("site-access-manager"), current, event -> {
        });
        traces = new TraceContext(tracer, new OtelPropagator(sdk.getPropagators(), sdk.getTracer("site-access-manager")));
    }

    @AfterEach
    void tearDown() {
        tracerProvider.close();
    }

    @Test
    void injectsTheCurrentTraceparentIntoTheKafkaHeaderCarrier() {
        Span request = tracer.nextSpan().name("http.gate.check-in").start();
        TraceContext.Captured captured;
        Map<String, String> headers = new LinkedHashMap<>();
        try (Tracer.SpanInScope ignored = tracer.withSpan(request)) {
            captured = traces.capture();
            traces.inject(headers);
        } finally {
            request.end();
        }

        assertThat(captured.present()).isTrue();
        assertThat(headers.get(TraceContext.TRACEPARENT)).isEqualTo(captured.traceparent());
        assertThat(captured.traceparent()).contains(request.context().traceId());
        assertThat(exporter.getFinishedSpanItems()).isNotEmpty();
    }

    @Test
    void restoredOutboxContextKeepsTheOriginalTraceId() {
        Span request = tracer.nextSpan().name("http.gate.check-in").start();
        TraceContext.Captured captured;
        try (Tracer.SpanInScope ignored = tracer.withSpan(request)) {
            captured = traces.capture();
        } finally {
            request.end();
        }

        Map<String, String> headers = new LinkedHashMap<>();
        try (TraceContext.Scope ignored = traces.restore(captured.traceparent(), captured.tracestate())) {
            traces.inject(headers);
        }

        assertThat(headers.get(TraceContext.TRACEPARENT)).contains(request.context().traceId());
        assertThat(TraceContext.normalize("not-a-traceparent")).isNull();
        traces.restore("%%%", null).close();
    }
}
