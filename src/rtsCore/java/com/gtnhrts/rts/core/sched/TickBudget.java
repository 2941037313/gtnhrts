package com.gtnhrts.rts.core.sched;

import com.gtnhrts.rts.core.runtime.Budget;
import com.gtnhrts.rts.core.runtime.Clock;
import java.util.Objects;

/** Per-tick wrapper over P012 Budget with unit accounting and optional millisecond limit. */
public final class TickBudget {
    private final SchedulerConfig config;
    private final Budget budget;

    public TickBudget(SchedulerConfig config, Clock clock, long tick) {
        this.config = Objects.requireNonNull(config, "config");
        Objects.requireNonNull(clock, "clock");
        if (tick < 0L) throw new IllegalArgumentException("tick must be >= 0");
        this.budget = config.maxMillisPerTick() > 0L
                ? Budget.of(config.maxMillisPerTick(), config.maxServiceUnitsPerTick(), clock)
                : Budget.ofUnits(config.maxServiceUnitsPerTick());
    }

    public boolean tryService() { return budget.tryConsume(1L); }
    public boolean exhausted() { return budget.exhausted(); }
    public long usedUnits() {
        return (long) config.maxServiceUnitsPerTick() - budget.remainingUnits();
    }
}
