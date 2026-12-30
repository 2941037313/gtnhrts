package com.gtnhrts.navigation.pathing;

import com.gtnhrts.navigation.FlightSafety;
import com.gtnhrts.navigation.FlightZone;
import com.gtnhrts.navigation.MovementStrategy;
import com.gtnhrts.navigation.api.Goal;
import com.gtnhrts.world.BlockPos3;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** 一次寻路的飞行条件。只持有区块和设置的快照，地面移动仍由 MoveType 计算。 */
public final class FlightPlan {
    final boolean airborne;
    final boolean canLaunch;
    final boolean preferFlight;
    final boolean allowNarrowPassages;
    final boolean mustLand;
    private final List<FlightZone> zones;
    private final AStarPathFinder.WalkArea walkArea;
    private final IWorldView world;
    private final Map<Long, Boolean> clearance = new HashMap<>();
    private final double walkCost;
    private final double flyCost;
    private final BlockPos3 recentLaunch;

    public FlightPlan(IWorldView world, BlockPos3 start, MovementStrategy strategy, boolean airborne,
                      boolean canLaunch, List<FlightZone> zones, AStarPathFinder.WalkArea walkArea) {
        this(world, start, strategy, FlightSafety.SAFE, airborne, canLaunch, zones, walkArea);
    }

    public FlightPlan(IWorldView world, BlockPos3 start, MovementStrategy strategy, FlightSafety safety,
                      boolean airborne, boolean canLaunch, List<FlightZone> zones, AStarPathFinder.WalkArea walkArea) {
        this(world, start, strategy, safety, airborne, canLaunch, zones, walkArea, null);
    }

    public FlightPlan(IWorldView world, BlockPos3 start, MovementStrategy strategy, FlightSafety safety,
                      boolean airborne, boolean canLaunch, List<FlightZone> zones, AStarPathFinder.WalkArea walkArea,
                      BlockPos3 recentLaunch) {
        this.world = world;
        this.recentLaunch = recentLaunch;
        allowNarrowPassages = safety == FlightSafety.AGGRESSIVE;
        this.zones = List.copyOf(zones);
        this.walkArea = walkArea;
        this.airborne = airborne;
        this.canLaunch = canLaunch && strategy.canTakeOff();
        preferFlight = strategy == MovementStrategy.FLIGHT;
        mustLand = airborne && (!strategy.canTakeOff() || restricted(start.x, start.y, start.z));
        walkCost = (world.allowSprint() ? ActionCosts.SPRINT_ONE_BLOCK_COST : ActionCosts.WALK_ONE_BLOCK_COST)
                / Math.max(.5, world.movementSpeedMultiplier());
        double air = 1.85 / Math.max(.5, world.flightSpeedMultiplier());
        flyCost = preferFlight ? Math.min(air, walkCost * .5) : air;
    }

    boolean restricted(int x, int y, int z) {
        return FlightZone.contains(zones, x, y, z) || walkArea != null && walkArea.contains(x, y, z);
    }

    /** 地面和空中的单格耗时不同，原先按疾跑估计会把起飞节点排在整条步行路线之后。 */
    double heuristicScale() {
        if (mustLand) return 0; // 附近能安全落脚就结束这一段，不受远处任务目标吸引。
        return Math.min(1, 1.16 * Math.min(walkCost, flyCost) / ActionCosts.SPRINT_ONE_BLOCK_COST);
    }

    double launchCost() { return preferFlight ? 1.25 : 11; }
    double landingCost() { return preferFlight ? 4.0 : 7.0; }

    boolean worthLaunching(double horizontal, int rise) {
        if (!canLaunch) return false;
        if (preferFlight) return horizontal >= 2 || rise > 1 || rise < -2;
        return rise >= 3 || rise < -3 || horizontal * (walkCost - flyCost) > launchCost() + landingCost() + 6;
    }

    boolean landingSite(int x, int y, int z) {
        return world.canWalkOn(x,y-1,z) && !world.isDangerous(x,y-1,z) && !world.isFarmland(x,y-1,z)
                && !world.isDoorway(x,y,z) && !world.isWater(x,y,z) && canDescendInto(x,y,z)
                && (!mustLand || !nearHazard(world,x,y,z));
    }

    public static boolean nearLaunch(BlockPos3 last, double x, double z) {
        return last != null && Math.abs(x - (last.x + .5)) < 2.5 && Math.abs(z - (last.z + .5)) < 2.5;
    }

    boolean launchSite(int x, int y, int z) {
        return canLaunch && !nearLaunch(recentLaunch, x + .5, z + .5)
                && clear(x,y,z) && clear(x,y+1,z) && landingSite(x,y,z);
    }

    boolean clear(int x, int y, int z) {
        if (y < 1 || y > 253) return false;
        long key = AStarPathFinder.packNodeKey(x,y,z);
        Boolean cached = clearance.get(key);
        if (cached != null) return cached;
        boolean result = !restricted(x,y,z) && world.isLoaded(x,z) && clearBody(world,x,y,z)
                && headroom(x,y,z)
                && !nearHazard(world,x,y,z);
        clearance.put(key, result);
        return result;
    }

    /** 头顶只有两格时不能按普通巡航高度硬撞。下层有空间就从下层通过，真正的窄道另行对中。 */
    private boolean headroom(int x, int y, int z) {
        if (world.bodyHeight() + FlightMotion.HEIGHT_OFFSET < 2.0 || world.canWalkThrough(x,y+2,z)) return true;
        return !world.canWalkThrough(x,y-1,z) && world.holdsAltitude() && FlightPassage.hasRoom(2,world.bodyHeight());
    }

    static boolean clearBody(IWorldView world, int x, int y, int z) {
        return world.canWalkThrough(x,y,z) && world.canWalkThrough(x,y+1,z)
                && !world.isWater(x,y,z) && !world.isWater(x,y+1,z)
                && !world.isClimbable(x,y,z) && !world.isDoorway(x,y,z)
                && !world.isDangerous(x,y-1,z) && !world.isDangerous(x,y,z) && !world.isDangerous(x,y+1,z);
    }

    /** 惯性会在转弯时把肩膀带进斜侧格，头顶和脚下也必须检查这圈邻格。 */
    static boolean nearHazard(IWorldView world, int x, int y, int z) {
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                for (int h = -1; h <= 2; h++) {
                    if (world.isFlightHazard(x+dx, y+h, z+dz)) return true;
                }
            }
        }
        return false;
    }

    /** 只有上下成对的管线允许在直线航段对准后穿越。侧向、转弯、起降仍保留安全间距。 */
    int straightClearance(int x, int y, int z) {
        if (clear(x,y,z)) return world.canWalkThrough(x,y+2,z) ? 4 : 2;
        // 安全飞行只走常规净空。上下各留一层的检查与 A*、起降和转弯共用。
        if (!allowNarrowPassages) return 0;
        if (y < 1 || y > 253 || restricted(x,y,z) || !world.isLoaded(x,z)) return 0;
        int gap = 0;
        // 进入和离开管道前一格就要检查同一个高度窗口，避免在出口提前下降。
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                int cx = x + dx, cz = z + dz;
                if (world.isFlightHazard(cx,y,cz) || world.isFlightHazard(cx,y+1,cz)) return 0;
                if (!world.isFlightHazard(cx,y-1,cz) && !world.isFlightHazard(cx,y+2,cz)) continue;
                if (!world.isFlightConduit(cx,y-1,cz)) return 0;
                int local = world.isFlightConduit(cx,y+2,cz) ? 2 : world.isFlightConduit(cx,y+3,cz) ? 3 : 0;
                if (local == 0 || gap != 0 && gap != local || local == 3 && world.isFlightHazard(cx,y+2,cz))
                    return 0;
                gap = local;
            }
        }
        if (gap == 0 || gap == 2 && !world.holdsAltitude() || !FlightPassage.hasRoom(gap,world.bodyHeight())) return 0;
        if (gap == 3 && restricted(x,y+1,z)) return 0;
        for (int layer = y; layer < y + gap; layer++) {
            if (!world.canWalkThrough(x,layer,z) || world.isDangerous(x,layer,z)
                    || world.isWater(x,layer,z) || world.isDoorway(x,layer,z) || world.isClimbable(x,layer,z)) return 0;
        }
        return gap;
    }

    boolean corridor(int x, int y, int z, int nx, int nz) {
        return clear(nx,y,nz) && (x == nx || z == nz || clear(nx,y,z) && clear(x,y,nz));
    }

    /** 下降需要潜行。身体离开整面玻璃之后才能按键，不能在穿墙的格子里转为下降。 */
    boolean canDescendInto(int x, int y, int z) {
        return !world.requiresUpright(x,y,z) && !world.requiresUpright(x,y+1,z)
                && !world.requiresUpright(x,y+2,z)
                && (world.bodyHeight() + FlightMotion.HEIGHT_OFFSET <= 2 || !world.requiresUpright(x,y+3,z));
    }

    private boolean descentSpace(int x, int y, int z) {
        return y > 0 && world.isLoaded(x,z) && clearBody(world,x,y,z) && !nearHazard(world,x,y,z);
    }

    /** 空中没有台阶、垫块或自由落体边。斜飞时身体经过的两个侧格也须完整可用。 */
    double cost(PathNode from, MoveType move, Goal goal) {
        int x = from.x + move.dx, y = from.y + move.dy, z = from.z + move.dz;
        if (mustLand) {
            // 接手已在空中的角色时先原地降落。只有下方被管道、水等阻挡才向旁边找落脚点。
            if (move == MoveType.FLIGHT_DOWN) return descentSpace(x,y,z) && canDescendInto(x,y,z) ? 1 : ActionCosts.COST_INF;
            if (move.dy != 0 || move.dx * move.dz != 0 || descentSpace(from.x,from.y-1,from.z) && canDescendInto(from.x,from.y-1,from.z)
                    || !descentSpace(x,y,z)) return ActionCosts.COST_INF;
            return 4;
        }
        if (move.dy != 0) {
            if (move != MoveType.FLIGHT_UP && move != MoveType.FLIGHT_DOWN || !clear(x,y,z))
                return ActionCosts.COST_INF;
            if (move == MoveType.FLIGHT_DOWN && !canDescendInto(x,y,z)) return ActionCosts.COST_INF;
            return move.dy > 0 ? 2.6 : 2.1;
        }
        if (!corridor(from.x, y, from.z, x, z)) return ActionCosts.COST_INF;
        double cost = flyCost * (move.dx != 0 && move.dz != 0 ? ActionCosts.SQRT_2 : 1);
        // 连续贴地比在开阔处巡航代价高，落点和低矮通道仍然可达。
        if (world.canWalkOn(x,y-1,z) && !goal.isInGoal(x,y,z)) cost += 2.4;
        return cost;
    }
}
