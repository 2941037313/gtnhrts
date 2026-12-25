package com.gtnhrts.rts.automation.nav.exec;

import com.gtnhrts.rts.api.nav.MovementPolicy;
import com.gtnhrts.rts.api.nav.PathNode;
import java.util.Objects;

/** Pure stuck oracle: per-node tick allowance plus no-movement window after inputs were sent. */
public final class StuckDetector {
    private final PathExecutionConfig config;

    public StuckDetector(PathExecutionConfig config) {
        this.config = Objects.requireNonNull(config, "config");
    }

    public boolean isStuck(PathNode node, MovementPolicy policy, ProgressTracker progress, long tick) {
        Objects.requireNonNull(node, "node");
        Objects.requireNonNull(policy, "policy");
        Objects.requireNonNull(progress, "progress");
        long nodeAllowance = (long) node.ticks() * config.nodeTickFactor() + policy.stuckTicks();
        if (progress.ticksOnNode(tick) > nodeAllowance) {
            return true;
        }
        return progress.ticksWithoutMovement(tick) >= policy.stuckTicks();
    }
}
