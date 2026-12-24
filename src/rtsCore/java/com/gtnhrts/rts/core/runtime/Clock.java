package com.gtnhrts.rts.core.runtime;

/** Injectable clock; wall time is for display only, monotonic time for elapsed measurements. */
public interface Clock {

    long epochMillis();

    long monotonicNanos();
}
