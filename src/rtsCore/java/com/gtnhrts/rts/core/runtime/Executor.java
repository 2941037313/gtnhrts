package com.gtnhrts.rts.core.runtime;

/**
 * Background execution port. Implementations reject work after shutdown with
 * {@link IllegalStateException} (RTS-RUN-003) and isolate task failures (RTS-RUN-004).
 */
public interface Executor {

    void execute(String label, Runnable task);

    default void execute(Runnable task) {
        execute("task", task);
    }

    void shutdown();
}
