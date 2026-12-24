package com.gtnhrts.rts.core.runtime;

import java.util.Objects;

/** Raised when main-thread-only work is attempted from another thread. */
public class MainThreadViolation extends IllegalStateException {

    private static final long serialVersionUID = 1L;

    private final String operation;
    private final String threadName;

    public MainThreadViolation(String operation, String threadName) {
        super(RuntimeCodes.MAIN_THREAD_VIOLATION + " MAIN_THREAD_VIOLATION "
                + Objects.requireNonNull(operation, "operation")
                + " @ " + Objects.requireNonNull(threadName, "threadName"));
        this.operation = operation;
        this.threadName = threadName;
    }

    public MainThreadViolation(String operation) {
        this(operation, Thread.currentThread().getName());
    }

    public String code() {
        return RuntimeCodes.MAIN_THREAD_VIOLATION;
    }

    public String operation() {
        return operation;
    }

    public String threadName() {
        return threadName;
    }
}
