package com.gtnhrts.rts.core.runtime;

import java.util.Objects;

/** Main-thread dispatch and assertion port. Implementations isolate task failures (RTS-RUN-004). */
public interface MainThread {

    boolean isMainThread();

    void execute(Runnable task);

    default void assertMainThread(String operation) {
        Objects.requireNonNull(operation, "operation");
        if (!isMainThread()) {
            throw new MainThreadViolation(operation, Thread.currentThread().getName());
        }
    }
}
