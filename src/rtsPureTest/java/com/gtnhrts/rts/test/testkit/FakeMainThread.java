package com.gtnhrts.rts.test.testkit;

import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.diag.Severity;
import com.gtnhrts.rts.core.runtime.MainThread;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Manual main-thread queue; runPending temporarily sets the thread identity. */
public final class FakeMainThread implements MainThread {
    private final DiagnosticSink sink;
    private final Deque<Runnable> queue = new ArrayDeque<>();
    private final List<Throwable> failures = new ArrayList<>();
    private boolean configuredMain;
    private boolean runningMain;

    public FakeMainThread(boolean main, DiagnosticSink sink) { this.configuredMain = main; this.sink = sink; }
    @Override public synchronized boolean isMainThread() { return configuredMain || runningMain; }
    public synchronized void setMainThread(boolean value) { configuredMain = value; }
    @Override public synchronized void execute(Runnable task) { queue.addLast(Objects.requireNonNull(task, "task")); }
    public synchronized int pending() { return queue.size(); }
    public synchronized int runPending() {
        int ran = 0;
        Boolean previous = runningMain;
        runningMain = true;
        try {
            while (!queue.isEmpty()) {
                Runnable task = queue.pollFirst();
                ran++;
                try { task.run(); } catch (Throwable failure) {
                    failures.add(failure);
                    if (sink != null) sink.emit(new DiagnosticEvent(0L, 0L, "test", "RTS-RUN-004", Severity.ERROR,
                            "main-task", "test", Map.of("label", "main-task", "exceptionClass", failure.getClass().getName()), null, null));
                }
            }
        } finally {
            runningMain = previous != null && previous;
        }
        return ran;
    }
    public synchronized List<Throwable> failures() { return List.copyOf(failures); }
}
