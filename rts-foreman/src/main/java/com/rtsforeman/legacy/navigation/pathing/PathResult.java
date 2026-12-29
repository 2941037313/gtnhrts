package com.rtsforeman.legacy.navigation.pathing;

import com.rtsforeman.legacy.navigation.api.Goal;
import com.rtsforeman.legacy.world.BlockPos3;

import java.util.Collections;
import java.util.List;

/**
 * 由 {@link AStarPathFinder} 返回的不可变已计算路径段。
 */
public final class PathResult {
    public final List<BlockPos3> positions;
    public final List<MoveType> moves;
    public final Goal goal;
    public final boolean reachedGoal;
    public final int nodesConsidered;
    public final long elapsedMs;

    public PathResult(List<BlockPos3> positions, List<MoveType> moves, Goal goal,
                      boolean reachedGoal, int nodesConsidered, long elapsedMs) {
        this.positions = Collections.unmodifiableList(positions);
        this.moves = Collections.unmodifiableList(moves);
        this.goal = goal;
        this.reachedGoal = reachedGoal;
        this.nodesConsidered = nodesConsidered;
        this.elapsedMs = elapsedMs;
    }

    public int length() {
        return positions.size();
    }

    public BlockPos3 start() {
        return positions.get(0);
    }

    public BlockPos3 dest() {
        return positions.get(positions.size() - 1);
    }
}
