package com.gtnhrts.rts.automation.nav.exec;

import com.gtnhrts.rts.api.nav.MovementPolicy;
import com.gtnhrts.rts.api.nav.Path;
import com.gtnhrts.rts.api.nav.PathNode;
import java.util.Objects;
import java.util.function.BooleanSupplier;

/**
 * Neutral execution constants and host-resolved movement key codes. Keys are injected, never a
 * global/static key table. Standard values: reach 0.35, tick factor 2, look step 15 degrees,
 * at most 4 synthetic events/tick, movement epsilon 0.05, eye height 1.62.
 */
public record PathExecutionConfig(int forwardKey, int jumpKey, int sneakKey, double nodeReachRadius,
        int nodeTickFactor, int lookStepDeg, int maxEventsPerTick, double movementEpsilon, double eyeHeight,
        BooleanSupplier mainThreadCheck) {
    public PathExecutionConfig {
        if (forwardKey <= 0 || jumpKey <= 0 || sneakKey <= 0
                || forwardKey == jumpKey || forwardKey == sneakKey || jumpKey == sneakKey) {
            throw new IllegalArgumentException("movement keys must be positive and distinct");
        }
        if (!Double.isFinite(nodeReachRadius) || nodeReachRadius <= 0 || nodeReachRadius >= 1) {
            throw new IllegalArgumentException("nodeReachRadius must be in (0, 1)");
        }
        if (nodeTickFactor < 1 || nodeTickFactor > 20) {
            throw new IllegalArgumentException("nodeTickFactor must be in [1, 20]");
        }
        if (lookStepDeg < 1 || lookStepDeg > 90) {
            throw new IllegalArgumentException("lookStepDeg must be in [1, 90]");
        }
        if (maxEventsPerTick < 1 || maxEventsPerTick > 8) {
            throw new IllegalArgumentException("maxEventsPerTick must be in [1, 8]");
        }
        if (!Double.isFinite(movementEpsilon) || movementEpsilon < 0) {
            throw new IllegalArgumentException("movementEpsilon must be finite >= 0");
        }
        if (!Double.isFinite(eyeHeight) || eyeHeight <= 0 || eyeHeight > 3) {
            throw new IllegalArgumentException("eyeHeight must be finite in (0, 3]");
        }
        Objects.requireNonNull(mainThreadCheck, "mainThreadCheck");
    }

    public static PathExecutionConfig standard(int forwardKey, int jumpKey, int sneakKey,
            BooleanSupplier mainThreadCheck) {
        return new PathExecutionConfig(forwardKey, jumpKey, sneakKey, 0.35d, 2, 15, 4, 0.05d, 1.62d,
                mainThreadCheck);
    }

    /** Tick budget derived only from path node ticks and policy counters; no wall clock. */
    public int maxExecutionTicks(Path path, MovementPolicy policy) {
        Objects.requireNonNull(path, "path");
        Objects.requireNonNull(policy, "policy");
        long nodeTicks = 0L;
        for (PathNode node : path.nodes()) {
            nodeTicks += Math.max(0, node.ticks());
        }
        long budget = nodeTicks * nodeTickFactor + (long) policy.stuckTicks() * (policy.maxRecalculations() + 1L);
        return (int) Math.min(Integer.MAX_VALUE, Math.max(1L, budget));
    }
}
