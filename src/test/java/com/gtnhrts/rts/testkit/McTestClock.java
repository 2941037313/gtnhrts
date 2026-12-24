package com.gtnhrts.rts.testkit;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

/** Deterministic clock available to r2Test/MC-classpath tests without depending on rtsPureTest output. */
public final class McTestClock extends Clock implements com.gtnhrts.rts.core.runtime.Clock {
    private long epochMillis;
    private long monotonicNanos;
    public McTestClock(long epochMillis) { this.epochMillis = epochMillis; }
    @Override public synchronized long epochMillis() { return epochMillis; }
    @Override public synchronized long monotonicNanos() { return monotonicNanos; }
    @Override public synchronized long millis() { return epochMillis; }
    @Override public synchronized Instant instant() { return Instant.ofEpochMilli(epochMillis); }
    @Override public ZoneId getZone() { return ZoneOffset.UTC; }
    @Override public Clock withZone(ZoneId zone) { return this; }
    public synchronized void advanceMillis(long delta) { epochMillis += delta; monotonicNanos += delta * 1_000_000L; }
    public synchronized void advanceWallMillis(long delta) { epochMillis += delta; }
    public synchronized void advanceNanos(long delta) { monotonicNanos += delta; }
    public synchronized void setWallMillis(long value) { epochMillis = value; }
}
