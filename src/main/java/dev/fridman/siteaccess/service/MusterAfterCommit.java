package dev.fridman.siteaccess.service;

import dev.fridman.siteaccess.tracing.TraceContext;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Component
public class MusterAfterCommit {

    private final TraceContext traces;

    public MusterAfterCommit(TraceContext traces) {
        this.traces = traces;
    }

    public void run(Runnable action) {
        TraceContext.Captured captured = traces.capture();
        Runnable restored = () -> {
            try (TraceContext.Scope ignored = traces.restore(captured.traceparent(), captured.tracestate())) {
                action.run();
            }
        };
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    restored.run();
                }
            });
            return;
        }
        restored.run();
    }
}
