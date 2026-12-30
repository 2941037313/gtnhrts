package com.gtnhrts.navigation.pathing;

import com.gtnhrts.navigation.api.Goal;
import com.gtnhrts.navigation.api.Goals;
import com.gtnhrts.world.BlockPos3;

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
    /** 已找到能交互的站位后，只在附近多看一小段，找不到更好的就用原路。 */
    private static final int EXIT_SEARCH_NODES = 128;
    // 四连高炉的楼梯可能在另一侧。给绕到梯口、逐级上楼留出空间，封顶时仍用已找到的侧面。
    private static final int SHARED_STAND_SEARCH_NODES = 1024;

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
    private final FlightPlan flight;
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
        this(new BlockPos3(startX, startY, startZ), goal, world, walkArea, null);
    }

    public AStarPathFinder(BlockPos3 start, Goal goal, IWorldView world, WalkArea walkArea, FlightPlan flight) {
        this.walkArea = walkArea;
        this.flight = flight;
        this.startX = start.x;
        this.startY = start.y;
        this.startZ = start.z;
        this.goal = goal;
        this.world = world;
    }

    // 只走干燥且能迈过去的路。斜穿水坑边缘也会碰水，向下跳一格则可能踩坏作物架。
    private boolean walkable(PathNode from, MoveType.MoveResult to) {
        if (!walkArea.contains(from.x,from.y,from.z) && !walkArea.contains(to.x,to.y,to.z)) return true;
        if (world.canFlyOrJetpack() && !world.canWalkOn(to.x, to.y - 1, to.z)) return false;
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
        requireComplete |= goal.requiresCompletePath();
        long startTime = System.currentTimeMillis();
        if (cancelRequested) return Optional.empty();
        if ((flight == null || !flight.mustLand) && goal.canStopAt(world, startX, startY, startZ)) {
            return Optional.of(new PathResult(
                    Collections.singletonList(new BlockPos3(startX, startY, startZ)),
                    Collections.emptyList(),
                    goal,
                    true,
                    1,
                    0L
            ));
        }

        var start = new BlockPos3(startX,startY,startZ);
        var shared = sharedStand(flight);
        var target = shared != null ? shared : Goals.approach(goal,start);
        var line = TravelLine.scan(world, start, target, requireComplete);
        if (line != null) {
            PathResult direct = flight == null ? null
                    : DirectPath.fly(world, flight, start, goal, line, () -> cancelRequested, startTime);
            // 平直路线会在第一个可见格停下，需要比较出口时交给下方同一次 A* 搜索。
            if (direct == null && walkArea == null && (walkExit() == null && shared == null || line.partial()))
                direct = DirectPath.walk(world,flight,start,goal,line,startTime);
            if (cancelRequested) return Optional.empty();
            if (direct != null && !crossesBlockedStep(direct, blockedStepCosts)) return Optional.of(direct);
        }
        long primaryDeadline = startTime + primaryTimeoutMs;
        long failureDeadline = startTime + failureTimeoutMs;
        // 地下掘进优先搜索能挖出的楼梯，避免空中节点抢完整个预算。仍保留混合寻路的机会。
        if (world.allowBreak() && flight != null && !flight.airborne && line != null && !line.partial()
                && target.y <= startY - 5 && !world.canWalkThrough(target.x,target.y,target.z)) {
            long budget = Math.min(primaryTimeoutMs, failureTimeoutMs) * 2 / 3;
            var ground = search(startTime, startTime + budget, startTime + budget, blockedStepCosts, true, null, goal);
            if (ground.isPresent() || cancelRequested) return ground;
        }
        Goal guide = line != null && line.partial() && (flight == null || !flight.mustLand)
                ? Goals.xz(line.end().x,line.end().z) : goal;
        return search(startTime, primaryDeadline, failureDeadline, blockedStepCosts, requireComplete, flight, guide);
    }

    private BlockPos3 sharedStand(FlightPlan plan) {
        if (!(goal instanceof Goals.VisibleStand stand)) return null;
        for (var p : stand.sharedStands()) {
            if (plan != null && !plan.mustLand && plan.clear(p.x, p.y, p.z)) return p;
            if (world.isSafeGround(p.x, p.y, p.z)) return p;
        }
        return null;
    }

    private Goals.WalkExit walkExit() {
        if (flight != null || !(goal instanceof Goals.VisibleStand stand) || stand.positions().size() < 2) return null;
        var exit = stand.walkExit();
        return exit == null || exit.supported().isEmpty() ? null : exit;
    }

    private Optional<PathResult> search(long startTime, long primaryDeadline, long failureDeadline,
                                        Map<Long, Map<Long, Double>> blockedStepCosts, boolean requireComplete,
                                        FlightPlan flight, Goal guide) {
        var shared = sharedStand(flight);
        if (shared != null && guide == goal) guide = Goals.block(shared);
        var nodes = new Nodes(guide, flight == null ? 1 : flight.heuristicScale());
        PathNode startNode = nodes.get(startX, startY, startZ, packNodeKey(startX, startY, startZ), flight != null && flight.airborne);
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
        boolean failing = true;
        int numNodes = 0;
        boolean touchedUnloadedChunk = false;
        Goals.WalkExit exit = walkExit();
        PathNode firstStand = null, withExit = null, bestShared = null;
        int bestRank = Integer.MAX_VALUE;
        int exitDeadline = Integer.MAX_VALUE;

        while (!openSet.isEmpty() && !cancelRequested && numNodes < exitDeadline) {
            if ((numNodes & 63) == 0) {
                long now = System.currentTimeMillis();
                if (now >= failureDeadline || (!requireComplete && !failing && now >= primaryDeadline)) {
                    break;
                }
            }

            PathNode current = openSet.removeLowest();
            numNodes++;

            boolean checkExit = false;
            if ((!current.airborne || !flight.mustLand) && goal.canStopAt(world, current.x, current.y, current.z)) {
                var pos = new BlockPos3(current.x, current.y, current.z);
                if (shared == null ? exit == null : shared.equals(pos))
                    return Optional.of(buildPath(current, true, numNodes, System.currentTimeMillis() - startTime));
                if (shared != null && goal instanceof Goals.VisibleStand stand) {
                    int rank = stand.sharedStands().indexOf(pos);
                    if (rank >= 0 && rank < bestRank) {
                        bestRank = rank;
                        bestShared = current;
                    }
                }
                if (firstStand == null) {
                    firstStand = current;
                    exitDeadline = numNodes + (shared == null ? EXIT_SEARCH_NODES : SHARED_STAND_SEARCH_NODES);
                }
                checkExit = exit != null && exit.supported().contains(pos)
                        && world.isSafeGround(current.x, current.y, current.z);
            }
            if (firstStand == null && guide != goal && guide.isInGoal(current.x, current.y, current.z)
                    && !world.isDoorway(current.x,current.y,current.z)) {
                return Optional.of(buildPath(current, false, numNodes, System.currentTimeMillis() - startTime));
            }

            if (current.airborne && flight.landingSite(current.x,current.y,current.z)) {
                // 同一格的地面和空中是两个状态。落地后可走入禁飞区，也可以从另一边重新起飞。
                long key = packNodeKey(current.x,current.y,current.z);
                PathNode land = nodes.get(current.x,current.y,current.z,key,false);
                if (relax(openSet, current, land, null, flight.landingCost()) && flight.mustLand)
                    return Optional.of(buildPath(land, false, numNodes, System.currentTimeMillis() - startTime));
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

                boolean launches = flight != null && !current.airborne && move == MoveType.FLIGHT_UP;
                if (current.airborne || launches) {
                    if (launches && !flight.launchSite(current.x,current.y,current.z)) continue;
                    res.x = nx;
                    res.y = ny;
                    res.z = nz;
                    res.cost = launches ? flight.launchCost() : flight.cost(current, move, goal);
                } else {
                    move.evaluate(world, current.x, current.y, current.z, res);
                }
                double actionCost = res.cost;
                if (actionCost >= ActionCosts.COST_INF || actionCost <= 0.0 || Double.isNaN(actionCost)
                        || !goal.allowsStep(current.y, res.y) || (walkArea != null && !current.airborne && !walkable(current,res))) {
                    continue;
                }

                long hash = packNodeKey(res.x, res.y, res.z);
                if (outgoingCosts != null) {
                    double penalty = outgoingCosts.getOrDefault(hash, 0.0);
                    if (!Double.isFinite(penalty)) continue;
                    actionCost += penalty;
                }
                // 复用本次扩展已验证的步子，保留限行、门、落差和受阻路段限制。高处优先能下楼的位置。
                if (checkExit && (move.dx != 0 || move.dz != 0) && world.isSafeGround(res.x, res.y, res.z)) {
                    if (shared == null && (current.y <= exit.next().y || res.y < current.y))
                        return Optional.of(buildPath(current, true, numNodes, System.currentTimeMillis() - startTime));
                    if (withExit == null) withExit = current;
                }
                PathNode neighbor = nodes.get(res.x, res.y, res.z, hash, current.airborne || launches);
                if (relax(openSet, current, neighbor, move, actionCost)) {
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

        if (!cancelRequested && firstStand != null) {
            PathNode fallback = withExit != null ? withExit : firstStand;
            return Optional.of(buildPath(bestShared != null ? bestShared : fallback, true, numNodes,
                    System.currentTimeMillis() - startTime));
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

    /** 绕过旧障碍后，余下的直线不必等整份阻塞记录过期才可使用。 */
    private static boolean crossesBlockedStep(PathResult path, Map<Long, Map<Long, Double>> costs) {
        if (costs.isEmpty()) return false;
        BlockPos3 prev = path.start();
        for (PathResult leg = path; leg != null; leg = leg.afterTakeoff) {
            for (BlockPos3 p : leg.positions) {
                var outgoing = costs.get(packNodeKey(prev.x,prev.y,prev.z));
                if (outgoing != null && outgoing.containsKey(packNodeKey(p.x,p.y,p.z))) return true;
                prev = p;
            }
        }
        return false;
    }

    private static boolean relax(BinaryHeapOpenSet openSet, PathNode from, PathNode to, MoveType move, double cost) {
        double total = from.cost + cost;
        if (to.cost - total <= MIN_IMPROVEMENT) return false;
        to.previous = from;
        to.moveFromPrevious = move;
        to.cost = total;
        to.combinedCost = total + to.estimatedCostToGoal;
        if (to.isOpen()) openSet.update(to);
        else openSet.insert(to);
        return true;
    }

    private record Nodes(Goal guide, double scale, Map<Long, PathNode> map) {
        Nodes(Goal guide, double scale) { this(guide, scale, new HashMap<>(4096)); }

        PathNode get(int x, int y, int z, long hash, boolean air) {
            // 1.7.10 的可达高度 1..254 只占低八位。对外的路段惩罚仍使用原坐标键。
            if (air) hash |= 0x100L;
            PathNode node = map.get(hash);
            if (node == null) {
                node = new PathNode(x,y,z,guide,air,scale);
                map.put(hash, node);
            }
            return node;
        }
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
        PathResult.Transition transition = PathResult.Transition.NONE;
        PathNode cur = endNode;
        PathNode launch = null, landing = null;
        boolean complete = reachedGoal;
        for (PathNode node = endNode; node.previous != null; node = node.previous) {
            if (node.airborne == node.previous.airborne) continue;
            cur = node.previous;
            if (node.airborne) launch = node;
            else landing = node.previous;
            transition = node.airborne ? PathResult.Transition.TAKE_OFF : PathResult.Transition.LAND;
            reachedGoal = false;
        }
        PathResult air = null;
        if (transition == PathResult.Transition.TAKE_OFF) {
            List<BlockPos3> segment = new ArrayList<>();
            List<MoveType> actions = new ArrayList<>();
            for (PathNode p = landing == null ? endNode : landing; ; p = p.previous) {
                segment.add(new BlockPos3(p.x,p.y,p.z));
                if (p == launch) break;
                actions.add(p.moveFromPrevious);
            }
            Collections.reverse(segment);
            Collections.reverse(actions);
            air = new PathResult(segment, actions, goal, complete && landing == null, numNodes, elapsedMs,
                    landing == null ? PathResult.Transition.NONE : PathResult.Transition.LAND);
        }
        while (cur != null) {
            positions.add(new BlockPos3(cur.x, cur.y, cur.z));
            if (cur.moveFromPrevious != null) {
                moves.add(cur.moveFromPrevious);
            }
            cur = cur.previous;
        }
        Collections.reverse(positions);
        Collections.reverse(moves);
        var straight = (flight == null || !flight.airborne) && walkArea == null
                ? DirectPath.groundLeg(world, positions) : null;
        return new PathResult(positions, moves, goal, reachedGoal, numNodes, elapsedMs, transition, straight, air);
    }
}
