package com.gtnhrts.rts.automation.nav.exec;

import com.gtnhrts.rts.api.nav.MovementPolicy;
import com.gtnhrts.rts.api.world.WorldPos;
import java.util.Objects;

/** Euclidean block-centre deviation from the active target node. */
public final class DeviationMonitor {
    public boolean exceeded(MovementPolicy policy, WorldPos feet, WorldPos targetNode) {
        Objects.requireNonNull(policy, "policy");
        Objects.requireNonNull(feet, "feet");
        Objects.requireNonNull(targetNode, "targetNode");
        if (feet.dimension() != targetNode.dimension()) {
            return true;
        }
        double dx = (double) targetNode.pos().x() - feet.pos().x();
        double dy = (double) targetNode.pos().y() - feet.pos().y();
        double dz = (double) targetNode.pos().z() - feet.pos().z();
        return Math.sqrt(dx * dx + dy * dy + dz * dz) > policy.maxDeviation();
    }
}
