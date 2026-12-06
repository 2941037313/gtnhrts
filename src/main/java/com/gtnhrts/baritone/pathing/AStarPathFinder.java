package com.gtnhrts.baritone.pathing;

import com.gtnhrts.baritone.api.BlockPos3;
import com.gtnhrts.baritone.api.Goal;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Clean 1.7.10 port of Baritone's A* pathfinder with incremental cost backoff and segmented calculation.
 */
public final class AStarPathFinder {
    private static final double[] COEFFICIENTS = {1.5, 2.0, 2.5, 3.0, 4.0, 5.0, 10.0};
    /** Extended backoff coefficients when {@code allowBreak == true} so high-tick stone staircases still advance downward. */
    private static final double[] BREAK_COEFFICIENTS = {1.5, 2.0, 3.0, 5.0, 10.0, 25.0, 60.0};
    private static final double MIN_IMPROVEMENT = 0.01;
    private static final int MIN_DIST_PATH = 5;

    private final int startX;
    private final int startY;
    private final int startZ;
    private final Goal goal;
    private final IWorldView world;
    private volatile boolean cancelRequested;

    public AStarPathFinder(BlockPos3 start, Goal goal, IWorldView world) {
        this(start.x, start.y, start.z, goal, world);
    }

    public AStarPathFinder(int startX, int startY, int startZ, Goal goal, IWorldView world) {
        this.startX = startX;
        this.startY = startY;
        this.startZ = startZ;
        this.goal = goal;
        this.world = world;
    }

    /** Bijective 64-bit block coordinate packing (26-bit signed X, 26-bit signed Z, 12-bit Y) with zero hash collisions. */
    public static long packNodeKey(int x, int y, int z) {
        return ((long) (x & 0x3FFFFFF) << 38) | ((long) (z & 0x3FFFFFF) << 12) | ((long) (y & 0xFFF));
    }

    public void cancel() {
        this.cancelRequested = true;
    }

    public Optional<PathResult> calculate(long primaryTimeoutMs, long failureTimeoutMs) {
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
                if (now >= failureDeadline || (!failing && now >= primaryDeadline)) {
                    break;
                }
            }

            PathNode current = openSet.removeLowest();
            numNodes++;

            if (goal.isInGoal(current.x, current.y, current.z)) {
                return Optional.of(buildPath(current, true, numNodes, System.currentTimeMillis() - startTime));
            }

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
                if (actionCost >= ActionCosts.COST_INF || actionCost <= 0.0 || Double.isNaN(actionCost)) {
                    continue;
                }

                long hash = packNodeKey(res.x, res.y, res.z);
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

        if (cancelRequested) {
            return Optional.empty();
        }

        // Complete graph exhaustion within loaded chunks (not timed out and never reached an unloaded chunk edge):
        // goal is provably unreachable, so never walk a partial path into a dead-end wall!
        if (openSet.isEmpty() && !touchedUnloadedChunk) {
            return Optional.empty();
        }

        // Incremental cost backoff: pick lowest coefficient that advances meaningfully toward goal
        for (int i = 0; i < coeffs.length; i++) {
            PathNode candidate = bestSoFar[i];
            if (candidate != null && candidate != startNode && distSqFromStart(candidate) >= MIN_DIST_PATH * MIN_DIST_PATH) {
                return Optional.of(buildPath(candidate, false, numNodes, System.currentTimeMillis() - startTime));
            }
        }

        // Allow short partial advance if goal is close and partially reachable across unloaded chunk boundary / timeout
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
