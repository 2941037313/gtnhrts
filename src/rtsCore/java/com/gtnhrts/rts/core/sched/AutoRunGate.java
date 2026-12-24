package com.gtnhrts.rts.core.sched;

/** Recovery gate; false suppresses leases, driver ticks and instruction admission. */
@FunctionalInterface
public interface AutoRunGate {
    boolean allowsAutoRun();
    static AutoRunGate alwaysTrue() { return () -> true; }
}
