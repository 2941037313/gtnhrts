package com.rtsforeman.legacy.navigation.pathing;

import com.rtsforeman.legacy.navigation.api.Goal;
import com.rtsforeman.legacy.world.BlockPos3;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Baritone A* 寻路算法的 1.7.10 整洁移植版，支持增量代价回退（backoff）与分段路径计算。
 */
public final class AStarPathFinder {
    private static final double[] COEFFICIENTS = {1.5, 2.0, 2.5, 3.0, 4.0, 5.0, 10.0};
    /** 当 {@code allowBreak == true} 时使用的扩展回退系数，确保耗时较高的挖石阶梯下行路径依然能向前推进。 */
    private static final double[] BREAK_COEFFICIENTS = {1.5, 2.0, 3.0, 5.0, 10.0, 25.0, 60.0};
    private static final double MIN_IMPROVEMENT = 0.01;
    private static final int MIN_DIST_PATH = 5;

    private final int startX;
    private final int startY;
    private final int startZ;
    private final Goal goal;
    private final IWorldView world;
    /** 只对穿过保护区的步子限行，区外仍由原版寻路决定。异步搜索只能读区域快照。 */
    @FunctionalInterface
    public interface WalkArea {
        boolean contains(int x, int y, int z);
    }

    private final WalkArea walkArea;
    private volatile boolean cancelRequested;

    public AStarPathFinder(BlockPos3 start, Goal goal, IWorldView world) {
        this(start.x, start.y, start.z, goal, world);
    }

    public AStarPathFinder(int startX, int startY, int startZ, Goal goal, IWorldView world) {
        this(startX, startY, startZ, goal, world, null);
    }

    public AStarPathFinder(BlockPos3 start, Goal goal, IWorldView world, WalkArea walkArea) {
        this(start.x,start.y,start.z,goal,world,walkArea);
    }

    private AStarPathFinder(int startX, int startY, int startZ, Goal goal, IWorldView world, WalkArea walkArea) {
        this.walkArea = walkArea;
        this.startX = startX;
        this.startY = startY;
        this.startZ = startZ;
        this.goal = goal;
        this.world = world;
    }

    // 只走干燥且能迈过去的路。斜穿水坑边缘也会碰水，向下跳一格则可能踩坏作物架。
    private boolean walkable(PathNode from, MoveType.MoveResult to) {
        if (!walkArea.contains(from.x,from.y,from.z) && !walkArea.contains(to.x,to.y,to.z)) return true;
        int dy = to.y - from.y;
        if (Math.abs(dy) > 1 || (dy != 0 && to.x == from.x && to.z == from.z)) return false;
        if (dy > 0 && !world.hasStepAssist() && !world.isBottomSlab(to.x,to.y-1,to.z)
                && !world.isStair(to.x,to.y-1,to.z)) return false;
        if (dy < 0 && !world.isBottomSlab(from.x,from.y-1,from.z)
                && !world.isStair(from.x,from.y-1,from.z)) return false;
        if (world.isWater(to.x,to.y,to.z) || world.isWater(to.x,to.y-1,to.z)
                || world.isWater(to.x,to.y+1,to.z)) return false;
        if (to.x == from.x || to.z == from.z) return true;
        return !world.isWater(to.x,to.y,from.z) && !world.isWater(from.x,to.y,to.z)
                && !world.isWater(to.x,to.y-1,from.z) && !world.isWater(from.x,to.y-1,to.z);
    }

    /** 双射 64 位方块坐标打包（26 位有符号 X、26 位有符号 Z、12 位 Y），零哈希冲突。 */
    public static long packNodeKey(int x, int y, int z) {
        return ((long) (x & 0x3FFFFFF) << 38) | ((long) (z & 0x3FFFFFF) << 12) | ((long) (y & 0xFFF));
    }

    public void cancel() {
        this.cancelRequested = true;
    }

    public Optional<PathResult> calculate(long primaryTimeoutMs, long failureTimeoutMs) {
        return calculate(primaryTimeoutMs, failureTimeoutMs, Collections.emptyMap());
    }

    /** 按有方向的路段加价，仅影响本次搜索；同一方块仍可从其他方向进入。 */
    public Optional<PathResult> calculate(long primaryTimeoutMs, long failureTimeoutMs,
                                          Map<Long, Map<Long, Double>> blockedStepCosts) {
        return calculate(primaryTimeoutMs, failureTimeoutMs, blockedStepCosts, false);
    }

    public Optional<PathResult> calculate(long primaryTimeoutMs, long failureTimeoutMs,
                                          Map<Long, Map<Long, Double>> blockedStepCosts, boolean requireComplete) {
        long startTime = System.currentTimeMillis();
        if (goal.isInGoal(startX, startY, startZ)) {
            return Optional.of(new PathResult(
                    Collections.singletonList(new BlockPos3(startX, startY, startZ)),
                    Collections.emptyList(),
                    goal,
                    true,
                    1,
                    0L
            ));
        }

        Map<Long, PathNode> map = new HashMap<>(4096);
        PathNode startNode = getOrCreate(map, startX, startY, startZ, packNodeKey(startX, startY, startZ));
        startNode.cost = 0.0;
        startNode.combinedCost = startNode.estimatedCostToGoal;

        BinaryHeapOpenSet openSet = new BinaryHeapOpenSet();
        openSet.insert(startNode);

        double[] coeffs = world.allowBreak() ? BREAK_COEFFICIENTS : COEFFICIENTS;
        PathNode[] bestSoFar = new PathNode[coeffs.length];
        double[] bestHeuristicSoFar = new double[coeffs.length];
        for (int i = 0; i < coeffs.length; i++) {
            bestSoFar[i] = startNode;
            bestHeuristicSoFar[i] = startNode.estimatedCostToGoal;
        }

        MoveType.MoveResult res = new MoveType.MoveResult();
        MoveType[] allMoves = MoveType.values();
        long primaryDeadline = startTime + primaryTimeoutMs;
        long failureDeadline = startTime + failureTimeoutMs;
        boolean failing = true;
        int numNodes = 0;
        boolean touchedUnloadedChunk = false;

        while (!openSet.isEmpty() && !cancelRequested) {
            if ((numNodes & 63) == 0) {
                long now = System.currentTimeMillis();
                if (now >= failureDeadline || (!requireComplete && !failing && now >= primaryDeadline)) {
                    break;
                }
            }

            PathNode current = openSet.removeLowest();
            numNodes++;

            // [FIX-066]：范围交互目标（如 GoalGetToBlock / GoalNear）严禁将门或栅栏门格当作驻留终点，必须一气呵成穿出到门另一侧完整格！
            boolean currentInDoorway = world.isDoorOrGate(current.x, current.y, current.z)
                    || world.isDoorOrGate(current.x, current.y + 1, current.z);
            if (goal.isInGoal(current.x, current.y, current.z)
                    && (!currentInDoorway || goal.allowsStoppingInDoorwayAt(current.x, current.y, current.z))) {
                return Optional.of(buildPath(current, true, numNodes, System.currentTimeMillis() - startTime));
            }

            Map<Long, Double> outgoingCosts = blockedStepCosts.isEmpty() ? null
                    : blockedStepCosts.get(packNodeKey(current.x, current.y, current.z));
            for (MoveType move : allMoves) {
                int nx = current.x + move.dx;
                int ny = current.y + move.dy;
                int nz = current.z + move.dz;
                if (ny < 1 || ny > 254) continue;
                if (!world.isLoaded(nx, nz)
                        || (move.dx != 0 && move.dz != 0
                        && (!world.isLoaded(current.x + move.dx, current.z) || !world.isLoaded(current.x, current.z + move.dz)))) {
                    touchedUnloadedChunk = true;
                    continue;
                }

                move.evaluate(world, current.x, current.y, current.z, res);
                double actionCost = res.cost;
                if (actionCost >= ActionCosts.COST_INF || actionCost <= 0.0 || Double.isNaN(actionCost)
                        || !goal.allowsStep(current.y, res.y) || (walkArea != null && !walkable(current,res))) {
                    continue;
                }

                long hash = packNodeKey(res.x, res.y, res.z);
                if (outgoingCosts != null) actionCost += outgoingCosts.getOrDefault(hash, 0.0);
                PathNode neighbor = getOrCreate(map, res.x, res.y, res.z, hash);
                double tentativeCost = current.cost + actionCost;
                if (neighbor.cost - tentativeCost > MIN_IMPROVEMENT) {
                    neighbor.previous = current;
                    neighbor.moveFromPrevious = move;
                    neighbor.cost = tentativeCost;
                    neighbor.combinedCost = tentativeCost + neighbor.estimatedCostToGoal;
                    if (neighbor.isOpen()) {
                        openSet.update(neighbor);
                    } else {
                        openSet.insert(neighbor);
                    }

                    for (int i = 0; i < coeffs.length; i++) {
                        double metric = neighbor.estimatedCostToGoal + neighbor.cost / coeffs[i];
                        if (bestHeuristicSoFar[i] - metric > MIN_IMPROVEMENT) {
                            bestHeuristicSoFar[i] = metric;
                            bestSoFar[i] = neighbor;
                            if (failing && distSqFromStart(neighbor) >= MIN_DIST_PATH * MIN_DIST_PATH) {
                                failing = false;
                            }
                        }
                    }
                }
            }
        }

        if (cancelRequested || requireComplete) {
            return Optional.empty();
        }

        // 已加载区块内的搜索图已完全穷尽（既未超时，也未触及未加载区块边界）：
        // 说明目标已被证明不可达，因此绝不走出半截路径撞进死胡同！
        if (openSet.isEmpty() && !touchedUnloadedChunk) {
            return Optional.empty();
        }

        // 增量代价回退：选取能向目标有效推进的最小系数
        for (int i = 0; i < coeffs.length; i++) {
            PathNode candidate = bestSoFar[i];
            if (candidate != null && candidate != startNode && distSqFromStart(candidate) >= MIN_DIST_PATH * MIN_DIST_PATH) {
                return Optional.of(buildPath(candidate, false, numNodes, System.currentTimeMillis() - startTime));
            }
        }

        // 若目标较近且因未加载区块边界或超时仅部分可达，则允许先走一小段局部推进路径
        PathNode bestFallback = bestSoFar[coeffs.length - 1];
        if (bestFallback != null && bestFallback != startNode
                && bestFallback.estimatedCostToGoal < startNode.estimatedCostToGoal - 0.5) {
            return Optional.of(buildPath(bestFallback, false, numNodes, System.currentTimeMillis() - startTime));
        }

        return Optional.empty();
    }

    private PathNode getOrCreate(Map<Long, PathNode> map, int x, int y, int z, long hash) {
        PathNode node = map.get(hash);
        if (node == null) {
            node = new PathNode(x, y, z, goal);
            map.put(hash, node);
        }
        return node;
    }

    private double distSqFromStart(PathNode node) {
        double dx = node.x - startX;
        double dy = node.y - startY;
        double dz = node.z - startZ;
        return dx * dx + dy * dy + dz * dz;
    }

    private PathResult buildPath(PathNode endNode, boolean reachedGoal, int numNodes, long elapsedMs) {
        List<BlockPos3> positions = new ArrayList<>();
        List<MoveType> moves = new ArrayList<>();
        PathNode cur = endNode;
        while (cur != null) {
            positions.add(new BlockPos3(cur.x, cur.y, cur.z));
            if (cur.moveFromPrevious != null) {
                moves.add(cur.moveFromPrevious);
            }
            cur = cur.previous;
        }
        Collections.reverse(positions);
        Collections.reverse(moves);
        return new PathResult(positions, moves, goal, reachedGoal, numNodes, elapsedMs);
    }
}
