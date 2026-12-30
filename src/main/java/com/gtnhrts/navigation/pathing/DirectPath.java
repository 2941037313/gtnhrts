package com.gtnhrts.navigation.pathing;

import com.gtnhrts.navigation.api.Goal;
import com.gtnhrts.navigation.api.Goals;
import com.gtnhrts.world.BlockPos3;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;

/** 先检查直达路线。开阔地只需线性扫描，起降列、屋顶、转角不通时交回混合 A*。 */
final class DirectPath {
    private DirectPath() {}

    /** 起降段与水平段分别校验；开阔地允许边升高边加速、边制动边下降。 */
    record Cruise(int first, int last, boolean riseClear, boolean descentClear, FlightPassage passage) {
        Cruise(int first, int last, boolean riseClear, boolean descentClear) {
            this(first, last, riseClear, descentClear, null);
        }

        int progress(PathResult path, double x, int y, double z) {
            BlockPos3 a = path.positions.get(first), b = path.positions.get(last);
            double dx = b.x - a.x, dz = b.z - a.z;
            double fraction = ((x - a.x - .5) * dx + (z - a.z - .5) * dz) / (dx * dx + dz * dz);
            if (fraction <= 0) return Math.min(first, Math.max(0, y - path.start().y));
            if (Math.hypot(x - b.x - .5, z - b.z - .5) <= .38)
                return Math.min(path.moves.size() - 1, last + Math.max(0, b.y - y));
            return first + Math.min(last - first - 1, Math.max(0,(int) (fraction * (last-first))));
        }
    }
    private static final MoveType[][] LEVEL = {
            {MoveType.DIAGONAL_NW, MoveType.TRAVERSE_WEST, MoveType.DIAGONAL_SW},
            {MoveType.TRAVERSE_NORTH, null, MoveType.TRAVERSE_SOUTH},
            {MoveType.DIAGONAL_NE, MoveType.TRAVERSE_EAST, MoveType.DIAGONAL_SE}
    };

    /** 混合路线的起飞前、落地后也要按剩余距离松键。只合并原本就走这条直线的普通步。 */
    static Cruise groundLeg(IWorldView world, List<BlockPos3> points) {
        int length = points.size() - 1;
        if (length < 1) return null;
        var start = points.get(0);
        var dest = points.get(length);
        int dx = dest.x - start.x, dz = dest.z - start.z;
        if (Math.max(Math.abs(dx), Math.abs(dz)) != length || start.y != dest.y
                || !world.isPlainFloor(start.x, start.y, start.z)) return null;
        for (int i = 1; i <= length; i++) {
            var p = points.get(i);
            var prev = points.get(i-1);
            if (p.y != start.y || p.x != start.x + Math.round((double) dx * i / length)
                    || p.z != start.z + Math.round((double) dz * i / length)
                    || !plainStep(world, prev.x, p.y, prev.z, p.x, p.z)) return null;
        }
        return new Cruise(0, length, false, false);
    }

    private static boolean plainStep(IWorldView world, int x, int y, int z, int nx, int nz) {
        return world.isPlainFloor(nx,y,nz) && (x == nx || z == nz
                || world.isPlainFloor(nx,y,z) && world.isPlainFloor(x,y,nz));
    }

    /** 水平视线通畅且沿途都是普通整块地面才直跑。台阶、桥、门、农田和踏板均交还逐步寻路。 */
    static PathResult walk(IWorldView world, FlightPlan plan, BlockPos3 start, Goal goal, TravelLine line, long startTime) {
        if (world.canFlyOrJetpack() || plan != null && plan.airborne || !goal.allowsStep(start.y,start.y)) return null;
        BlockPos3 dest = line.end();
        if (dest.y != start.y) return null;
        int dx = dest.x - start.x, dz = dest.z - start.z;
        int length = Math.max(Math.abs(dx),Math.abs(dz));
        if (length == 0 || length > 512 || !world.isPlainFloor(start.x,start.y,start.z)) return null;
        if (plan != null && plan.worthLaunching(line.distance(),0)) return null;
        List<BlockPos3> points = new ArrayList<>();
        List<MoveType> moves = new ArrayList<>();
        points.add(start);
        int x = start.x, y = start.y, z = start.z;
        for (int i = 1; i <= length; i++) {
            int nx = start.x + (int) Math.round((double) dx * i / length);
            int nz = start.z + (int) Math.round((double) dz * i / length);
            if (!plainStep(world, x, y, z, nx, nz)) return null;
            points.add(new BlockPos3(nx,y,nz));
            moves.add(LEVEL[1+nx-x][1+nz-z]);
            boolean arrived = goal.canStopAt(world,nx,y,nz);
            if (arrived || i == length && line.partial()) {
                return new PathResult(points,moves,goal,arrived,points.size(),System.currentTimeMillis() - startTime,
                        PathResult.Transition.NONE,new Cruise(0,i,false,false));
            }
            x = nx;
            z = nz;
        }
        return null;
    }

    /** 试飞前从已加载地形找落点。悬空几十格时也能直接下降，不用在空中逐层横向搜索。 */
    private static BlockPos3 groundApproach(IWorldView world, FlightPlan plan, BlockPos3 start, Goals.GroundNear goal) {
        if (!world.isLoaded(goal.x(), goal.z())) return null;
        BlockPos3 best = null;
        double bestDistance = Double.POSITIVE_INFINITY;
        for (int x = goal.x() - goal.radius(); x <= goal.x() + goal.radius(); x++) {
            for (int z = goal.z() - goal.radius(); z <= goal.z() + goal.radius(); z++) {
                if (!goal.isInGoal(x, start.y, z) || !world.isLoaded(x,z)) continue;
                for (int y = 253; y > 0; y--) {
                    if (!world.canWalkOn(x,y-1,z) || !goal.canStopAt(world,x,y,z) || !plan.clear(x,y,z)) continue;
                    var candidate = new BlockPos3(x,y,z);
                    double distance = candidate.distSq(start);
                    if (distance < bestDistance) {
                        bestDistance = distance;
                        best = candidate;
                    }
                    if (y <= start.y) break;
                }
            }
        }
        return best;
    }

    static PathResult fly(IWorldView world, FlightPlan plan, BlockPos3 start, Goal goal, TravelLine line,
                           BooleanSupplier cancelled, long startTime) {
        if (plan.mustLand || !plan.clear(start.x,start.y,start.z)) return null;
        BlockPos3 target = !line.partial() && goal instanceof Goals.GroundNear ground
                ? groundApproach(world, plan, start, ground) : line.end();
        if (target == null) return null;
        int dx = target.x - start.x, dz = target.z - start.z;
        int length = Math.max(Math.abs(dx), Math.abs(dz));
        if (length > 512 || !world.isLoaded(target.x,target.z)) return null;
        if (!plan.airborne && (!plan.worthLaunching(line.distance(),target.y - start.y)
                || !plan.launchSite(start.x,start.y,start.z))) return null;

        int minimum = Math.max(start.y + (plan.airborne ? 0 : 1), target.y);
        int high = line.cruiseHeight(minimum, plan.airborne);
        if (line.partial()) {
            PathResult route = highRoute(plan, start, target, high, goal, false, cancelled, startTime);
            if (route != null || high == minimum || cancelled.getAsBoolean()) return route;
            // 有低矮屋顶时先沿可通行的直线离开，再由后续已加载路段决定高度。
            return highRoute(plan, start, target, minimum, goal, false, cancelled, startTime);
        }

        // 共用站位要飞到选定位置。其他开窗任务仍可在靠近玩家的一侧提前停下。
        int travel = Math.max(1, length);
        boolean shared = goal instanceof Goals.VisibleStand stand && stand.sharedStands().contains(target);
        for (int i = shared ? length : Math.max(0,length-4); i <= length; i++) {
            int x = start.x + (int) Math.round((double) dx * i / travel);
            int z = start.z + (int) Math.round((double) dz * i / travel);
            if (!goal.canStopAt(world,x,target.y,z) || !plan.clear(x,target.y,z)) continue;
            int min = minimum;
            var dest = new BlockPos3(x, target.y, z);
            if (line.distance() >= 96) {
                PathResult route = highRoute(plan, start, dest, high, goal, true, cancelled, startTime);
                if (route != null) return route;
            }
            int cruise = min;
            if (i >= 4 && (world.canWalkOn(start.x,min-1,start.z) || world.canWalkOn(x,min-1,z)
                    || world.canWalkOn(start.x,min-2,start.z))) {
                cruise = Math.max(min, Math.max(start.y, target.y) + (plan.airborne ? 1 : 2));
            }
            int limit = Math.min(253, min + Math.min(16, 2 + i / 3));
            for (int y = min; y <= limit; y++) {
                if (cancelled.getAsBoolean() || !plan.clear(start.x,y,start.z) || !plan.clear(x,y,z)) break;
                boolean low = y < cruise && y < limit && plan.clear(start.x,y+1,start.z) && plan.clear(x,y+1,z);
                if (low && (!plan.airborne || !plan.allowNarrowPassages)) continue;
                PathResult route = trace(plan, start, dest, y, goal, true, startTime);
                // 管线贴地铺设时，不能为了保持普通巡航高度而跳过通道本身。
                if (route != null && (!low || route.cruise != null && route.cruise.passage() != null)) return route;
            }
            break;
        }
        return null;
    }

    private static PathResult highRoute(FlightPlan plan, BlockPos3 start, BlockPos3 target, int high, Goal goal,
                                        boolean complete, BooleanSupplier cancelled, long startTime) {
        for (int y = high; y <= Math.min(253, high + 32); y += 4) {
            if (cancelled.getAsBoolean() || !plan.clear(start.x,y,start.z)) break;
            // 只有终段才下降。不能把每一段的临时端点当成落地点。
            var dest = complete ? target : new BlockPos3(target.x, y, target.z);
            var path = trace(plan,start,dest,y,goal,complete,startTime);
            if (path != null) return path;
        }
        return null;
    }

    private static PathResult trace(FlightPlan plan, BlockPos3 start, BlockPos3 dest, int y, Goal goal,
                                    boolean complete, long startTime) {
        List<BlockPos3> points = new ArrayList<>();
        List<MoveType> moves = new ArrayList<>();
        points.add(start);
        if (!vertical(plan, goal, points, moves, y)) return null;
        int first = points.size() - 1;
        int dx = dest.x - start.x, dz = dest.z - start.z;
        int length = Math.max(Math.abs(dx), Math.abs(dz));
        int x = start.x, z = start.z;
        if (length > 0 && !goal.allowsStep(y,y)) return null;
        int gap = 4;
        for (int i = 1; i <= length; i++) {
            int nx = start.x + (int) Math.round((double) dx * i / length);
            int nz = start.z + (int) Math.round((double) dz * i / length);
            int room = plan.straightClearance(nx, y, nz);
            if (x != nx && z != nz) {
                room = Math.min(room, plan.straightClearance(x, y, nz));
                room = Math.min(room, plan.straightClearance(nx, y, z));
            }
            // 两侧管线间距变化、出口不够整个身体离开时，优先另找通路。
            if (room == 0 || room < 4 && (gap < 4 && room != gap || i == length)) return null;
            gap = Math.min(gap, room);
            points.add(new BlockPos3(nx,y,nz));
            moves.add(LEVEL[1+nx-x][1+nz-z]);
            x = nx;
            z = nz;
        }
        if (!vertical(plan, goal, points, moves, dest.y)) return null;
        long elapsed = System.currentTimeMillis() - startTime;
        int skip = plan.airborne ? 0 : 1;
        Cruise cruise = null;
        if (length > 0) {
            int last = first + length;
            // 只有上升途中整条走廊均为空才允许同步加速，高速装备可能在爬升完成前横跨整段。
            boolean rise = first == 0 || openColumnRange(plan,points,first,last,start.y,false);
            boolean descent = openColumnRange(plan,points,Math.max(first,last - 2),last,dest.y,true);
            var passage = gap < 4 ? new FlightPassage(y, y + gap) : null;
            cruise = new Cruise(first - skip,last - skip,rise,descent,passage);
        }
        PathResult air = new PathResult(points.subList(skip,points.size()), moves.subList(skip,moves.size()),
                goal,complete,points.size(),elapsed, PathResult.Transition.NONE,cruise);
        return plan.airborne ? air : new PathResult(List.of(start), List.of(), goal, false, points.size(), elapsed,
                PathResult.Transition.TAKE_OFF, null, air);
    }

    private static boolean openColumnRange(FlightPlan plan, List<BlockPos3> points, int first, int last, int low,
                                           boolean descending) {
        for (int i = first; i <= last; i++) {
            var p = points.get(i);
            var prev = points.get(Math.max(first,i-1));
            for (int y = low; y < p.y; y++) {
                if (!plan.corridor(prev.x,y,prev.z,p.x,p.z)) return false;
                if (descending && !plan.canDescendInto(p.x,y,p.z)) return false;
            }
        }
        return true;
    }

    private static boolean vertical(FlightPlan plan, Goal goal, List<BlockPos3> points,
                                    List<MoveType> moves, int targetY) {
        BlockPos3 p = points.get(points.size()-1);
        int step = Integer.compare(targetY,p.y);
        for (int y = p.y; y != targetY; y += step) {
            if (!goal.allowsStep(y,y+step) || !plan.clear(p.x,y+step,p.z)
                    || step < 0 && !plan.canDescendInto(p.x,y+step,p.z)) return false;
            points.add(new BlockPos3(p.x,y+step,p.z));
            moves.add(step > 0 ? MoveType.FLIGHT_UP : MoveType.FLIGHT_DOWN);
        }
        return true;
    }
}
