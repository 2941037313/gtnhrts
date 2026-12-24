package com.gtnhrts.rts.test.core.task.testkit;

import com.gtnhrts.rts.core.runtime.Ticker;

/** Deterministic manually advanced session tick. */
public final class ManualTicker implements Ticker {

    private long tick;

    public ManualTicker() {
        this(0L);
    }

    public ManualTicker(long initial) {
        if (initial < 0L) {
            throw new IllegalArgumentException("initial tick must be >= 0");
        }
        this.tick = initial;
    }

    @Override
    public long tick() {
        return tick;
    }

    public void set(long value) {
        if (value < 0L) {
            throw new IllegalArgumentException("tick must be >= 0");
        }
        tick = value;
    }

    public long advance() {
        tick++;
        return tick;
    }
}
