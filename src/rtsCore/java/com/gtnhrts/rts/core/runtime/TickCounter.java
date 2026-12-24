package com.gtnhrts.rts.core.runtime;

/** Single-writer monotonic tick counter. Not thread-safe; only the tick owner advances it. */
public final class TickCounter implements Ticker {

    private long tick;

    public TickCounter() {
        this(0L);
    }

    /** Creates a counter positioned at an already persisted non-negative tick. */
    public TickCounter(long initialTick) {
        if (initialTick < 0) {
            throw new IllegalArgumentException("initialTick must be >= 0");
        }
        this.tick = initialTick;
    }

    @Override
    public long tick() {
        return tick;
    }

    public long advance() {
        if (tick == Long.MAX_VALUE) {
            throw new IllegalStateException("TickCounter cannot advance beyond Long.MAX_VALUE");
        }
        tick++;
        return tick;
    }
}
