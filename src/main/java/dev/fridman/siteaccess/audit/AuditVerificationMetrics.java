package dev.fridman.siteaccess.audit;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.MeterBinder;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.stereotype.Component;

@Component
public class AuditVerificationMetrics implements MeterBinder {

    private final AtomicReference<Double> result = new AtomicReference<>(-1d);

    public void record(AuditVerification verification) {
        result.set(verification.intact() ? 1d : 0d);
    }

    @Override
    public void bindTo(MeterRegistry registry) {
        Gauge.builder("audit.verification.result", result, AtomicReference::get)
                .description("Last audit chain verification: 1 ok, 0 broken, -1 if verify has not run")
                .register(registry);
    }
}
