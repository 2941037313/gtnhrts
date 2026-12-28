package com.gtnhrts.rts.autocore.production.driver;

import com.gtnhrts.rts.api.plan.PlanStatus;
import java.util.Objects;

/** Pure plan-status/generation gate; never computes or modifies a Plan. */
public final class ReplanTrigger {
    public static final int LOCAL_TOP_UPS = 8, ORDER_REPLANS = 10, MATERIAL_REPLANS = 12;
    public enum Kind { NONE, EXECUTE, DISCARD_STALE, REPLAN, CHANGED_ROUTE_OR_QUANTITY, BUDGET_EXHAUSTED, WAIT_SELECTION, NO_SOLUTION }
    public record Trigger(Kind kind, boolean executable, boolean discardOld, boolean replan, boolean shortageProof, String code) { }
    public Trigger evaluate(PlanStatus status, boolean generationMatches, boolean routeOrQuantityChanged, boolean fresh) {
        Objects.requireNonNull(status, "status");
        if (!fresh) return new Trigger(Kind.DISCARD_STALE, false, true, true, false, "RTS-EXEC-018");
        switch (status) {
            case READY:
                if (!generationMatches) return new Trigger(Kind.DISCARD_STALE, false, true, true, false, "RTS-EXEC-018");
                if (routeOrQuantityChanged) return new Trigger(Kind.CHANGED_ROUTE_OR_QUANTITY, false, true, true, false, "RTS-EXEC-006");
                return new Trigger(Kind.EXECUTE, true, false, false, false, "");
            case STALE: return new Trigger(Kind.DISCARD_STALE, false, true, true, false, "RTS-EXEC-018");
            case NO_SOLUTION: return new Trigger(Kind.NO_SOLUTION, false, true, true, true, "RTS-RES-002");
            case CANCELLED: return new Trigger(Kind.DISCARD_STALE, false, true, true, false, "RTS-EXEC-016");
            case BUDGET_EXHAUSTED: return new Trigger(Kind.BUDGET_EXHAUSTED, false, true, true, false, "RTS-EXEC-016");
            case UNSUPPORTED: return new Trigger(Kind.NO_SOLUTION, false, true, true, false, "RTS-EXEC-016");
            case WAITING_FOR_SELECTION: return new Trigger(Kind.WAIT_SELECTION, false, true, true, false, "RTS-EXEC-016");
            default: return new Trigger(Kind.DISCARD_STALE, false, true, true, false, "RTS-EXEC-018");
        }
    }
    public boolean withinLimit(int used, Kind kind) {
        int max = kind == Kind.NO_SOLUTION ? MATERIAL_REPLANS : ORDER_REPLANS;
        return used >= 0 && used < max;
    }
}
