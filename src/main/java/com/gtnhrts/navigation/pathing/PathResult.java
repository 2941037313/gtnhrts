package com.gtnhrts.navigation.pathing;

import com.gtnhrts.navigation.api.Goal;
import com.gtnhrts.world.BlockPos3;

import java.util.Collections;
import java.util.List;

/**
 * 由 {@link AStarPathFinder} 返回的不可变已计算路径段。
 */
public final class PathResult {
    public final List<BlockPos3> positions;
    public final List<MoveType> moves;
    /** 只执行当前移动方式的一段。起飞到达预定格时能直接接续下一段。 */
    public enum Transition { NONE, TAKE_OFF, LAND }
    public final Transition transition;
    final DirectPath.Cruise cruise;
    final PathResult afterTakeoff;
    public final Goal goal;
    public final boolean reachedGoal;
    public final int nodesConsidered;
    public final long elapsedMs;

    public PathResult(List<BlockPos3> positions, List<MoveType> moves, Goal goal,
                      boolean reachedGoal, int nodesConsidered, long elapsedMs) {
        this(positions, moves, goal, reachedGoal, nodesConsidered, elapsedMs, Transition.NONE);
    }

    PathResult(List<BlockPos3> positions, List<MoveType> moves, Goal goal, boolean reachedGoal,
               int nodesConsidered, long elapsedMs, Transition transition) {
        this(positions, moves, goal, reachedGoal, nodesConsidered, elapsedMs, transition, null);
    }

    PathResult(List<BlockPos3> positions, List<MoveType> moves, Goal goal, boolean reachedGoal,
               int nodesConsidered, long elapsedMs, Transition transition, DirectPath.Cruise cruise) {
        this(positions, moves, goal, reachedGoal, nodesConsidered, elapsedMs, transition, cruise, null);
    }

    PathResult(List<BlockPos3> positions, List<MoveType> moves, Goal goal, boolean reachedGoal,
               int nodesConsidered, long elapsedMs, Transition transition, DirectPath.Cruise cruise, PathResult afterTakeoff) {
        this.afterTakeoff = afterTakeoff;
        this.cruise = cruise;
        this.transition = transition;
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
