package com.gtnhrts.rts.core.replay;

/** Pure manual clock: fixed epoch, monotonic tick/nanos; no wall-clock or threads. */
public final class ReplayClock {
    private long epochMillis;
    private long nanos;
    private long tick;
    public ReplayClock(long initialEpochMillis) { if (initialEpochMillis < 0) throw new IllegalArgumentException("negative epoch"); epochMillis = initialEpochMillis; }
    public synchronized long tick() { return tick; }
    public synchronized long epochMillis() { return epochMillis; }
    public synchronized long monotonicNanos() { return nanos; }
    public synchronized long advanceTicks(long delta) {
        if (delta < 0) throw new IllegalArgumentException("ticks must advance");
        tick += delta; epochMillis += delta * 50L; nanos += delta * 50_000_000L; return tick;
    }
    public synchronized long advanceMillis(long delta) {
        if (delta < 0) throw new IllegalArgumentException("time must advance");
        epochMillis += delta; nanos += delta * 1_000_000L; tick += delta / 50L; return epochMillis;
    }
}
