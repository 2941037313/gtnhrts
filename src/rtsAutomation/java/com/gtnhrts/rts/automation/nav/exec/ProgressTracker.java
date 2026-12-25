package com.gtnhrts.rts.automation.nav.exec;

import com.gtnhrts.rts.api.world.WorldPos;
import java.util.Objects;

/** Tracks node-relative elapsed/no-movement ticks using snapshot positions only. */
public final class ProgressTracker {
    private int nodeIndex = -1;
    private long nodeEnteredTick;
    private WorldPos feet;
    private long lastMovementTick;
    private boolean moved;

    public void enterNode(int index, long tick, WorldPos currentFeet) {
        if (index < 0 || tick < 0) {
            throw new IllegalArgumentException("invalid progress node/tick");
        }
        this.nodeIndex = index;
        this.nodeEnteredTick = tick;
        this.lastMovementTick = tick;
        this.feet = Objects.requireNonNull(currentFeet, "currentFeet");
        this.moved = false;
    }

    public void observe(long tick, WorldPos currentFeet) {
        Objects.requireNonNull(currentFeet, "currentFeet");
        if (feet == null) {
            enterNode(0, tick, currentFeet);
            return;
        }
        if (!feet.equals(currentFeet)) {
            feet = currentFeet;
            lastMovementTick = tick;
            moved = true;
        }
    }

    public int nodeIndex() {
        return nodeIndex;
    }

    public long nodeEnteredTick() {
        return nodeEnteredTick;
    }

    public long ticksOnNode(long tick) {
        return Math.max(0L, tick - nodeEnteredTick);
    }

    public long ticksWithoutMovement(long tick) {
        return Math.max(0L, tick - lastMovementTick);
    }

    public boolean movedSinceNode() {
        return moved;
    }

    public WorldPos lastFeet() {
        return feet;
    }
}
