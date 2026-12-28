package com.gtnhrts.rts.addons.bees.driver;

import com.gtnhrts.rts.addons.bees.model.BeeRoute;
import java.util.Objects;

/** Immutable route cursor: current route, next proven step, round/wait/replan counters. */
public record BeePlanCursor(BeeRoute route, int nextStep, int round, int replans, long waitedTicks) {
    public BeePlanCursor {
        Objects.requireNonNull(route, "route");
        if (!route.found()) throw new IllegalArgumentException("cursor requires a found route");
        if (nextStep < 0 || nextStep > route.steps().size() || round < 0 || replans < 0 || waitedTicks < 0)
            throw new IllegalArgumentException("invalid cursor counters");
    }

    public static BeePlanCursor start(BeeRoute route) { return new BeePlanCursor(route, 0, 0, 0, 0); }

    public boolean hasNext() { return nextStep < route.steps().size(); }

    public BeePlanCursor advanceStep() {
        if (!hasNext()) throw new IllegalStateException("no next route step");
        return new BeePlanCursor(route, nextStep + 1, round, replans, waitedTicks);
    }

    public BeePlanCursor nextRound() { return new BeePlanCursor(route, nextStep, round + 1, replans, waitedTicks); }

    public BeePlanCursor addWait(long ticks) {
        if (ticks < 0) throw new IllegalArgumentException("wait increment must be >= 0");
        return new BeePlanCursor(route, nextStep, round, replans, waitedTicks + ticks);
    }

    public BeePlanCursor replan(BeeRoute replacement, BeeReplanPolicy policy) {
        Objects.requireNonNull(replacement, "replacement");
        Objects.requireNonNull(policy, "policy");
        if (!replacement.found()) throw new IllegalArgumentException("replanned route must be found");
        if (!policy.canReplan(replans)) throw new IllegalStateException("replan budget exhausted");
        return new BeePlanCursor(replacement, 0, round, replans + 1, waitedTicks);
    }
}
