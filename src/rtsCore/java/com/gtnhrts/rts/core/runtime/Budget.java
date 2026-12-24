package com.gtnhrts.rts.core.runtime;

/**
 * Single-operation consumption budget for units and/or monotonic elapsed time.
 * Not thread-safe; exhausted budgets stay exhausted and never throw on consumption.
 */
public final class Budget {

    private final boolean unitsLimited;
    private final boolean timeLimited;
    private final long maxMillis;
    private final long maxUnits;
    private final Clock clock;
    private final long startNanos;
    private long consumedUnits;

    private Budget(boolean unitsLimited, boolean timeLimited, long maxMillis, long maxUnits, Clock clock) {
        this.unitsLimited = unitsLimited;
        this.timeLimited = timeLimited;
        this.maxMillis = maxMillis;
        this.maxUnits = maxUnits;
        this.clock = clock;
        this.startNanos = timeLimited ? clock.monotonicNanos() : 0L;
    }

    public static Budget unlimited() {
        return new Budget(false, false, 0L, 0L, null);
    }

    public static Budget ofMillis(long maxMillis, Clock clock) {
        if (maxMillis < 0) {
            throw new IllegalArgumentException("maxMillis must be >= 0");
        }
        if (clock == null) {
            throw new IllegalArgumentException("clock must not be null for a time budget");
        }
        return new Budget(false, true, maxMillis, 0L, clock);
    }

    public static Budget ofUnits(long maxUnits) {
        if (maxUnits < 0) {
            throw new IllegalArgumentException("maxUnits must be >= 0");
        }
        return new Budget(true, false, 0L, maxUnits, null);
    }

    public static Budget of(long maxMillis, long maxUnits, Clock clock) {
        if (maxMillis < 0) {
            throw new IllegalArgumentException("maxMillis must be >= 0");
        }
        if (maxUnits < 0) {
            throw new IllegalArgumentException("maxUnits must be >= 0");
        }
        if (clock == null) {
            throw new IllegalArgumentException("clock must not be null for a time budget");
        }
        return new Budget(true, true, maxMillis, maxUnits, clock);
    }

    public boolean tryConsume(long units) {
        if (units < 0) {
            throw new IllegalArgumentException("units must be >= 0");
        }
        if (exhausted()) {
            return false;
        }
        if (!unitsLimited) {
            return true;
        }
        if (units > maxUnits - consumedUnits) {
            return false;
        }
        consumedUnits += units;
        return true;
    }

    public boolean exhausted() {
        if (unitsLimited && consumedUnits >= maxUnits) {
            return true;
        }
        return timeLimited && elapsedMillis() >= maxMillis;
    }

    public long elapsedMillis() {
        if (!timeLimited) {
            return 0L;
        }
        long elapsedNanos = clock.monotonicNanos() - startNanos;
        if (elapsedNanos <= 0L) {
            return 0L;
        }
        return elapsedNanos / 1_000_000L;
    }

    public long remainingUnits() {
        if (!unitsLimited) {
            return Long.MAX_VALUE;
        }
        long remaining = maxUnits - consumedUnits;
        return remaining > 0L ? remaining : 0L;
    }

    public long remainingMillis() {
        if (!timeLimited) {
            return Long.MAX_VALUE;
        }
        long remaining = maxMillis - elapsedMillis();
        return remaining > 0L ? remaining : 0L;
    }
}
