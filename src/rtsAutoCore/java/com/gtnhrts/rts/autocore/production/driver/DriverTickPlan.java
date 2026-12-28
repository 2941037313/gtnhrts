package com.gtnhrts.rts.autocore.production.driver;

import java.util.Objects;

/** A driver tick may choose exactly one bounded cursor action. */
public record DriverTickPlan(Action action, int stageIndex, String code, long tick) {
    public enum Action { WAIT, PLAN, DISPATCH, ADVANCE_MACHINE, COLLECT, RELEASE, REPLAN, COMPLETE, FAIL, ATTENTION, PAUSED, CANCELLED }
    public DriverTickPlan {
        Objects.requireNonNull(action, "action");
        if (stageIndex < -1 || tick < 0L) throw new IllegalArgumentException("tick plan");
        code = code == null ? "" : code;
    }
}
