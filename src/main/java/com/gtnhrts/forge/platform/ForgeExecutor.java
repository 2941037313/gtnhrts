package com.gtnhrts.forge.platform;

import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.diag.Severity;
import com.gtnhrts.rts.core.runtime.Executor;
import com.gtnhrts.rts.core.runtime.RuntimeCodes;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Single daemon background worker for pure computation; never touches Minecraft or the world. */
public final class ForgeExecutor implements Executor {

    private static final String THREAD_NAME = "gtnhrts-r2-bg";
    private static final String MESSAGE_KEY = "rts.core.runtime.backgroundTaskFailed";
    private final DiagnosticSink diagnostics;
    private volatile boolean shutdown;
    private final ExecutorService worker;

    public ForgeExecutor(DiagnosticSink diagnostics) {
        this.diagnostics = Objects.requireNonNull(diagnostics, "diagnostics");
        this.worker = Executors.newSingleThreadExecutor(runnable -> {
            Thread thread = new Thread(runnable, THREAD_NAME);
            thread.setDaemon(true);
            return thread;
        });
    }

    @Override
    public void execute(String label, Runnable task) {
        Objects.requireNonNull(task, "task");
        if (label == null || label.trim().isEmpty()) {
            throw new IllegalArgumentException("label must not be empty");
        }
        if (shutdown) {
            throw new IllegalStateException("ForgeExecutor is shut down");
        }
        try {
            worker.execute(() -> runIsolated(label, task));
        } catch (java.util.concurrent.RejectedExecutionException rejected) {
            throw new IllegalStateException("ForgeExecutor is shut down", rejected);
        }
    }

    private void runIsolated(String label, Runnable task) {
        try {
            task.run();
        } catch (Throwable failure) {
            if (failure instanceof ThreadDeath) {
                throw (ThreadDeath) failure;
            }
            Map<String, String> fields = new LinkedHashMap<>();
            fields.put("message_key", MESSAGE_KEY);
            fields.put("label", safeLabel(label));
            fields.put("exception_class", failure.getClass().getName());
            try {
                diagnostics.emit(new DiagnosticEvent(0L, 0L, "forge.executor", RuntimeCodes.BACKGROUND_FAILURE,
                        Severity.WARN, null, "runtime", fields, failure.getClass().getName(), null));
            } catch (RuntimeException ignored) {
                // A failing diagnostic sink must not escape the worker boundary.
            }
        }
    }

    private static String safeLabel(String label) {
        String trimmed = label.trim();
        return trimmed.length() <= 64 ? trimmed : trimmed.substring(0, 64);
    }

    @Override
    public void shutdown() {
        if (shutdown) {
            return;
        }
        shutdown = true;
        worker.shutdown();
    }
}
