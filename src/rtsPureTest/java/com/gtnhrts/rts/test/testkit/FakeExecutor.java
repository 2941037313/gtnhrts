package com.gtnhrts.rts.test.testkit;

import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.diag.Severity;
import com.gtnhrts.rts.core.runtime.Executor;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** FIFO queued executor with manual deterministic draining. */
public final class FakeExecutor implements Executor {
    private final DiagnosticSink sink;
    private final Deque<Task> queue = new ArrayDeque<>();
    private final List<Throwable> failures = new ArrayList<>();
    private final List<String> labels = new ArrayList<>();
    private boolean shutdown;
    private record Task(String label, Runnable action) {}
    public FakeExecutor(DiagnosticSink sink) { this.sink = sink; }
    @Override public synchronized void execute(String label, Runnable task) {
        Objects.requireNonNull(task, "task");
        if (label == null || label.trim().isEmpty()) throw new IllegalArgumentException("label must be non-empty");
        if (shutdown) throw new IllegalStateException("RTS-RUN-003 executor is shut down");
        queue.addLast(new Task(label, task));
    }
    public synchronized boolean runNext() {
        Task task = queue.pollFirst();
        if (task == null) return false;
        labels.add(task.label());
        try { task.action().run(); } catch (Throwable failure) { failures.add(failure); record(task.label(), failure); }
        return true;
    }
    public synchronized int runAll() { int count = 0; while (runNext()) count++; return count; }
    public synchronized int pending() { return queue.size(); }
    public synchronized List<Throwable> failures() { return List.copyOf(failures); }
    public synchronized List<String> labels() { return List.copyOf(labels); }
    private void record(String label, Throwable failure) {
        if (sink != null) sink.emit(new DiagnosticEvent(0L, 0L, "test", "RTS-RUN-004", Severity.ERROR, label, "test",
                Map.of("label", label, "exceptionClass", failure.getClass().getName()), null, null));
    }
    @Override public synchronized void shutdown() { shutdown = true; }
}
