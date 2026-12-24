package com.gtnhrts.rts.test.testkit;

import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.diag.Severity;
import com.gtnhrts.rts.core.runtime.Executor;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Inline deterministic executor; task Throwables become RTS-RUN-004 and never escape execute. */
public final class DirectExecutor implements Executor {
    private final DiagnosticSink sink;
    private final List<Throwable> failures = new ArrayList<>();
    private final List<String> labels = new ArrayList<>();
    private boolean shutdown;

    public DirectExecutor(DiagnosticSink sink) { this.sink = sink; }
    @Override public synchronized void execute(String label, Runnable task) {
        Objects.requireNonNull(task, "task");
        if (label == null || label.trim().isEmpty()) throw new IllegalArgumentException("label must be non-empty");
        if (shutdown) throw new IllegalStateException("RTS-RUN-003 executor is shut down");
        labels.add(label);
        try { task.run(); } catch (Throwable failure) { failures.add(failure); record(label, failure); }
    }
    private void record(String label, Throwable failure) {
        if (sink != null) {
            sink.emit(new DiagnosticEvent(0L, 0L, "test", "RTS-RUN-004", Severity.ERROR, label, "test",
                    Map.of("label", label, "exceptionClass", failure.getClass().getName()), null, null));
        }
    }
    @Override public synchronized void shutdown() { shutdown = true; }
    public synchronized List<Throwable> failures() { return List.copyOf(failures); }
    public synchronized List<String> labels() { return List.copyOf(labels); }
}
