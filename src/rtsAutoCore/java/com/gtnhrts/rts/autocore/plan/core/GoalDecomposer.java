package com.gtnhrts.rts.autocore.plan.core;

import com.gtnhrts.rts.api.plan.Goal;
import com.gtnhrts.rts.api.resource.ResourceKey;
import java.util.Objects;

/** Stock-first goal decomposition: confirmed stock is used before any production route. */
final class GoalDecomposer {

    private GoalDecomposer() {
    }

    static int takeConfirmedStock(AllocationLedger ledger, Goal goal) {
        Objects.requireNonNull(ledger, "ledger");
        Objects.requireNonNull(goal, "goal");
        return ledger.takeGoalStock(goal.key(), goal.amount());
    }

    static int remaining(int amount, int taken) {
        return Math.max(0, amount - taken);
    }
}
