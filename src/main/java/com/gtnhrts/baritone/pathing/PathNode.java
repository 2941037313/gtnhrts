package com.gtnhrts.baritone.pathing;

import com.gtnhrts.baritone.api.Goal;

/**
 * Node in Baritone's A* search graph, carrying heap index for O(log N) decrease-key updates.
 */
public final class PathNode {
    public final int x;
    public final int y;
    public final int z;
    public final double estimatedCostToGoal;
    public double cost;
    public double combinedCost;
    public PathNode previous;
    public MoveType moveFromPrevious;
    public int heapPosition;

    public PathNode(int x, int y, int z, Goal goal) {
        this.x = x;
        this.y = y;
        this.z = z;
        this.estimatedCostToGoal = goal.heuristic(x, y, z);
        this.cost = ActionCosts.COST_INF;
        this.combinedCost = ActionCosts.COST_INF;
        this.previous = null;
        this.moveFromPrevious = null;
        this.heapPosition = -1;
    }

    public boolean isOpen() {
        return heapPosition != -1;
    }
}
