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

    /** 等玩家带来新地形再预取，给异步搜索预留约两秒。起降必须先按本段计划完成。 */
    public boolean needsContinuation(int index, double speed) {
        if (reachedGoal || transition != Transition.NONE || moves.size() < 6 || goal.requiresCompletePath()) return false;
        int first = cruise == null ? 0 : cruise.first();
        int lead = Math.min((moves.size() - first) / 2, Math.max(24, (int) Math.ceil(speed * 42)));
        return index >= moves.size() - lead;
    }

    /** 两边都验证过的同向平直段才能跨接缝看向远处。转弯、窄缝、台阶和起降仍在原点交接。 */
    BlockPos3 forwardAim(PathResult next) {
        if (next == null || goal != next.goal || reachedGoal || transition != Transition.NONE
                || !dest().equals(next.start()) || cruise == null || next.cruise == null
                || cruise.last() != moves.size() || next.cruise.first() != 0
                || cruise.passage() != null || next.cruise.passage() != null) return null;
        BlockPos3 a = positions.get(cruise.first()), b = dest(), c = next.positions.get(next.cruise.last());
        double x = b.x - a.x, z = b.z - a.z, u = c.x - b.x, v = c.z - b.z;
        if (a.y != b.y || c.y != b.y || x * u + z * v <= .999 * Math.hypot(x,z) * Math.hypot(u,v)) return null;
        return c;
    }

    boolean atJoin(BlockPos3 feet, boolean continuous) {
        BlockPos3 b = dest();
        if (b.equals(feet)) return true;
        if (!continuous || feet.y != b.y || cruise == null) return false;
        BlockPos3 a = positions.get(cruise.first());
        double x = b.x - a.x, z = b.z - a.z, dx = feet.x - b.x, dz = feet.z - b.z;
        return dx * dx + dz * dz <= 16 && dx * x + dz * z > 0 && Math.abs(dx * z - dz * x) <= .8 * Math.hypot(x,z);
    }
}
