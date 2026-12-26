package com.gtnhrts.rts.autocore.production.line;

import com.gtnhrts.rts.api.plan.PassiveLine;
import java.util.Map;
import java.util.Objects;

/** Passive lines are observed only: never supply, inventory, batches, completion or prediction. */
public final class PassiveLineGuard {
    public static final String PASSIVE_LINE_EXPECTED = "RTS-EXEC-016";

    public enum Use { OBSERVATION, SUPPLY, INVENTORY, PLANNED_BATCH, COMPLETION_CONDITION, PREDICTION }

    public record Decision(boolean allowed, String blockerCode, boolean predictable, String reason) {
        public Decision {
            Objects.requireNonNull(blockerCode, "blockerCode");
            Objects.requireNonNull(reason, "reason");
            if (predictable) throw new IllegalArgumentException("passive line is never predictable");
            if (allowed && !blockerCode.isEmpty()) throw new IllegalArgumentException("allowed carries no code");
            if (!allowed && blockerCode.isEmpty()) throw new IllegalArgumentException("rejected needs code");
        }
    }

    private PassiveLineGuard() {
    }

    public static boolean predictable(PassiveLine line) {
        Objects.requireNonNull(line, "line");
        return false;
    }

    /**
     * Only read-only observation is allowed; claiming predictable output is always rejected,
     * and every supply/inventory/batch/completion/prediction use is rejected with 016.
     */
    public static Decision evaluate(PassiveLine line, Use use, boolean claimsPredictable) {
        Objects.requireNonNull(line, "line");
        Objects.requireNonNull(use, "use");
        if (claimsPredictable) {
            return new Decision(false, PASSIVE_LINE_EXPECTED, false, "passive-cannot-be-predictable");
        }
        if (use == Use.OBSERVATION) {
            return new Decision(true, "", false, "read-only-observation");
        }
        return new Decision(false, PASSIVE_LINE_EXPECTED, false, "passive-not-" + use.name().toLowerCase());
    }

    /** Passive observations never enter confirmedStock/available/planner supply. */
    public static Map<String, Integer> confirmedStock(PassiveLine line, Map<String, Integer> observed) {
        Objects.requireNonNull(line, "line");
        Objects.requireNonNull(observed, "observed");
        return Map.of();
    }

    public static Decision observe(PassiveLine line) {
        return evaluate(line, Use.OBSERVATION, false);
    }
}
