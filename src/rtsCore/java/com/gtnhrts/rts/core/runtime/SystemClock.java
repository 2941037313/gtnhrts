package com.gtnhrts.rts.core.runtime;

/** Production clock backed by the JVM system clocks. */
public enum SystemClock implements Clock {
    INSTANCE;

    @Override
    public long epochMillis() {
        return System.currentTimeMillis();
    }

    @Override
    public long monotonicNanos() {
        return System.nanoTime();
    }
}
