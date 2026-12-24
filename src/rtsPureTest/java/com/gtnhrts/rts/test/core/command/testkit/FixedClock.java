package com.gtnhrts.rts.test.core.command.testkit;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

/** Deterministic wall clock for audit timestamps; it never reads the system clock. */
public final class FixedClock extends Clock {

    private long millis;

    public FixedClock(long millis) {
        setMillis(millis);
    }

    public void setMillis(long value) {
        if (value < 0L) {
            throw new IllegalArgumentException("millis must be >= 0");
        }
        this.millis = value;
    }

    @Override
    public ZoneId getZone() {
        return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
        return this;
    }

    @Override
    public Instant instant() {
        return Instant.ofEpochMilli(millis);
    }

    @Override
    public long millis() {
        return millis;
    }
}
