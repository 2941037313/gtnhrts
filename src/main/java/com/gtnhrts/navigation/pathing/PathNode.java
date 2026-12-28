package com.gtnhrts.navigation.pathing;

import com.gtnhrts.navigation.api.Goal;

/**
 * A* 搜索图中的路径节点，记录二叉堆下标以支持 O(log N) 的键值减小（decrease-key）更新。
 */
public final class PathNode {
    public final int x;
    public final int y;
    public final int z;
    public final double estimatedCostToGoal;
    final boolean airborne;
    public double cost;
    public double combinedCost;
    public PathNode previous;
    public MoveType moveFromPrevious;
    public int heapPosition;

    public PathNode(int x, int y, int z, Goal goal) {
        this(x, y, z, goal, false, 1);
    }

    PathNode(int x, int y, int z, Goal goal, boolean airborne, double scale) {
        this.airborne = airborne;
        this.x = x;
        this.y = y;
        this.z = z;
        this.estimatedCostToGoal = goal.heuristic(x, y, z) * scale;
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
