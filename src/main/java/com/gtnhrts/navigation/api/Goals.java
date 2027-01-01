package com.gtnhrts.navigation.api;

import com.gtnhrts.building.projection.ProjectionMath;
import com.gtnhrts.navigation.pathing.ActionCosts;
import com.gtnhrts.world.BlockPos3;

import java.util.List;
import java.util.Set;

/**
 * 常用的寻路目标（GoalBlock、GoalNear、GoalGetToBlock、GoalXZ、GoalComposite）。
 */
public final class Goals {
    private Goals() {}

    public static Goal block(BlockPos3 pos) {
        return new GoalBlock(pos);
    }

    /** 只接受能碰到掉落物的邻格，允许物品落在台面等不能直接站立的位置。 */
    public static Goal pickup(BlockPos3 pos, double x, double z) {
        List<Goal> options = new java.util.ArrayList<>();
        for (int dx = -1; dx <= 1; dx++) for (int dz = -1; dz <= 1; dz++) {
            if (Math.abs(pos.x + dx + 0.5 - x) < 1.3 && Math.abs(pos.z + dz + 0.5 - z) < 1.3)
                options.add(block(pos.offset(dx, 0, dz)));
        }
        return composite(options);
    }

    public static Goal near(BlockPos3 pos, int range) {
        return new GoalNear(pos, range);
    }

    public static Goal near(int x, int y, int z, int range) {
        return new GoalNear(new BlockPos3(x, y, z), range);
    }

    /** 提供试飞方向。候选点仍须通过完整的目标、视线和停靠判定。 */
    public static BlockPos3 approach(Goal goal, BlockPos3 start) {
        if (goal instanceof GoalBlock g) return new BlockPos3(g.x,g.y,g.z);
        if (goal instanceof GoalXZ g) return new BlockPos3(g.x,start.y,g.z);
        if (goal instanceof GroundNear g) return new BlockPos3(g.x,start.y,g.z);
        if (goal instanceof GoalNear g) return new BlockPos3(g.x,g.y,g.z);
        if (goal instanceof GoalGetToBlock g) return new BlockPos3(g.x,g.y,g.z);
        if (goal instanceof GoalAdjacentBlock g) return new BlockPos3(g.x,g.y,g.z);
        if (goal instanceof GoalPlaceBlock g) return new BlockPos3(g.x,g.y,g.z);
        if (goal instanceof VisibleStand g) {
            return g.positions().stream().min(java.util.Comparator.comparingDouble(p -> p.distSq(start))).orElse(null);
        }
        if (goal instanceof GoalComposite g) {
            BlockPos3 best = null;
            for (Goal member : g.goals) {
                BlockPos3 p = approach(member, start);
                if (p != null && (best == null || p.distSq(start) < best.distSq(start))) best = p;
            }
            return best;
        }
        return goal.approachFrom(start);
    }

    public static Goal xz(int x, int z) {
        return new GoalXZ(x, z);
    }

    /** 油田只提供水平坐标。未加载目标区块时先向中心靠近，每段路线都按实际地形检查落点。 */
    public record GroundNear(int x, int z, int radius) implements Goal {
        @Override public boolean requiresGround() { return true; }

        @Override public boolean isInGoal(int px, int py, int pz) {
            long dx = (long) px - x, dz = (long) pz - z;
            return dx * dx + dz * dz <= (long) radius * radius;
        }

        @Override public boolean canStopAt(StopView world, int px, int py, int pz) {
            return world != null && Goal.super.canStopAt(world, px, py, pz) && world.isSafeGround(px, py, pz);
        }

        @Override public double heuristic(int px, int py, int pz) {
            return Math.max(0, blockHeuristic(x - px, 0, z - pz) - radius * ActionCosts.SPRINT_ONE_BLOCK_COST);
        }

        @Override public String toString() { return "(X=" + x + ", Z=" + z + ", r=" + radius + ")"; }
    }

    public static Goal composite(List<Goal> goals) {
        return new GoalComposite(goals);
    }

    public static Goal getToBlock(BlockPos3 pos) {
        return new GoalGetToBlock(pos);
    }

    /** 在客户端标记有稳定支撑的格子。异步寻路仍可选其余能交互的位置。 */
    public record WalkExit(BlockPos3 next, Set<BlockPos3> supported) {
        public WalkExit {
            supported = Set.copyOf(supported);
        }
    }

    /** 候选均已在客户端验证视线。一次搜索全部站位，避免为同个密室逐批重算。 */
    public record VisibleStand(BlockPos3 target, Set<BlockPos3> positions, boolean requiresCompletePath,
                               WalkExit walkExit, List<BlockPos3> sharedStands) implements Goal {
        public VisibleStand(BlockPos3 target, Set<BlockPos3> positions, boolean requiresCompletePath, WalkExit walkExit) {
            this(target, positions, requiresCompletePath, walkExit, List.of());
        }

        public boolean preferDestination() { return walkExit != null || !sharedStands.isEmpty(); }

        public VisibleStand(BlockPos3 target, Set<BlockPos3> positions) {
            this(target, positions, true);
        }

        public VisibleStand(BlockPos3 target, Set<BlockPos3> positions, boolean requiresCompletePath) {
            this(target, positions, requiresCompletePath, null);
        }

        public VisibleStand {
            positions = Set.copyOf(positions);
            if (!sharedStands.isEmpty()) sharedStands = sharedStands.stream().filter(positions::contains).toList();
            if (positions.isEmpty()) throw new IllegalArgumentException("No visible stand position");
        }

        @Override public boolean isInGoal(int x, int y, int z) {
            return positions.contains(new BlockPos3(x, y, z));
        }

        @Override public double heuristic(int x, int y, int z) {
            return blockHeuristic(target.x - x, target.y - y, target.z - z);
        }

        @Override public String toString() { return "VisibleStand" + target + " (" + positions.size() + ")"; }
    }

    public static Goal placeBlock(BlockPos3 targetPos, net.minecraftforge.common.util.ForgeDirection preferredSide) {
        return new GoalPlaceBlock(targetPos, preferredSide);
    }

    /**
     * 纯幂等性检查：当 NavigationEngine 已在以相同的破坏/放置权限计算或执行等价目标时返回 true，
     * 避免重复调用 {@code setGoalAndPath} 导致正在运行的 A* 被取消并重新启动。
     */
    public static boolean shouldKeepActiveSearch(Goal activeGoal,
                                                 boolean activeBreak,
                                                 boolean activePlace,
                                                 boolean engineBusy,
                                                 Goal requestedGoal,
                                                 boolean requestedBreak,
                                                 boolean requestedPlace) {
        return engineBusy
                && activeGoal != null
                && requestedGoal != null
                && activeBreak == requestedBreak
                && activePlace == requestedPlace
                && activeGoal.equals(requestedGoal);
    }

    /**
     * 站在原版方块放置触及范围内（距 {@code targetPos} <= 3.5 格），同时严格处于 {@code targetPos} 所在柱体/碰撞箱之外，
     * 确保玩家自身不会阻挡方块放置。当 {@code preferredSide} 为水平朝向时，还会温和引导寻路偏向该侧，
     * 使玩家看向 {@code targetPos} 放置时能自然让 GT 机器朝向 {@code preferredSide}。
     */
    public static final class GoalPlaceBlock implements Goal {
        public final int x, y, z;
        public final net.minecraftforge.common.util.ForgeDirection preferredSide;

        public GoalPlaceBlock(BlockPos3 pos, net.minecraftforge.common.util.ForgeDirection preferredSide) {
            this.x = pos.x;
            this.y = pos.y;
            this.z = pos.z;
            this.preferredSide = preferredSide != null ? preferredSide : net.minecraftforge.common.util.ForgeDirection.UNKNOWN;
        }

        @Override
        public boolean isInGoal(int px, int py, int pz) {
            int prefDx = (preferredSide != net.minecraftforge.common.util.ForgeDirection.UNKNOWN && preferredSide.offsetY == 0)
                    ? preferredSide.offsetX : 0;
            int prefDz = (preferredSide != net.minecraftforge.common.util.ForgeDirection.UNKNOWN && preferredSide.offsetY == 0)
                    ? preferredSide.offsetZ : 0;
            return ProjectionMath.isInPlaceGoal(
                    this.x, this.y, this.z, prefDx, prefDz, px, py, pz);
        }

        @Override
        public double heuristic(int px, int py, int pz) {
            int tx = this.x + (preferredSide.offsetY == 0 ? preferredSide.offsetX * 2 : 0);
            int tz = this.z + (preferredSide.offsetY == 0 ? preferredSide.offsetZ * 2 : 0);
            return blockHeuristic(tx - px, this.y - py, tz - pz);
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof GoalPlaceBlock)) return false;
            GoalPlaceBlock that = (GoalPlaceBlock) o;
            return x == that.x && y == that.y && z == that.z && preferredSide == that.preferredSide;
        }

        @Override
        public int hashCode() {
            int result = x;
            result = 31 * result + y;
            result = 31 * result + z;
            result = 31 * result + (preferredSide != null ? preferredSide.hashCode() : 0);
            return result;
        }

        @Override
        public String toString() {
            return "GoalPlaceBlock(" + x + "," + y + "," + z + ", side=" + preferredSide + ")";
        }
    }

    public static double blockHeuristic(int dx, int dy, int dz) {
        double ax = Math.abs(dx);
        double az = Math.abs(dz);
        double straight = Math.abs(ax - az);
        double diagonal = Math.min(ax, az);
        double horiz = (straight + diagonal * ActionCosts.SQRT_2) * ActionCosts.SPRINT_ONE_BLOCK_COST;
        double vert = dy > 0 ? dy * ActionCosts.JUMP_ONE_BLOCK_COST : (-dy) * ActionCosts.FALL_ONE_BLOCK_COST;
        return horiz + vert;
    }

    public static final class GoalBlock implements Goal {
        public final int x, y, z;

        public GoalBlock(int x, int y, int z) {
            this.x = x;
            this.y = y;
            this.z = z;
        }

        public GoalBlock(BlockPos3 pos) {
            this(pos.x, pos.y, pos.z);
        }

        @Override
        public boolean isInGoal(int x, int y, int z) {
            return this.x == x && this.y == y && this.z == z;
        }

        @Override
        public boolean allowsStoppingInDoorwayAt(int x, int y, int z) {
            return isInGoal(x, y, z);
        }

        @Override
        public double heuristic(int x, int y, int z) {
            return blockHeuristic(this.x - x, this.y - y, this.z - z);
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof GoalBlock)) return false;
            GoalBlock that = (GoalBlock) o;
            return x == that.x && y == that.y && z == that.z;
        }

        @Override
        public int hashCode() {
            return 31 * (31 * x + y) + z;
        }

        @Override
        public String toString() {
            return "GoalBlock(" + x + "," + y + "," + z + ")";
        }
    }

    public static final class GoalNear implements Goal {
        public final int x, y, z;
        public final long rangeSq;

        public GoalNear(BlockPos3 pos, int range) {
            this.x = pos.x;
            this.y = pos.y;
            this.z = pos.z;
            this.rangeSq = (long) range * range;
        }

        @Override
        public boolean isInGoal(int x, int y, int z) {
            long dx = (long)x - this.x;
            long dy = (long)y - this.y;
            long dz = (long)z - this.z;
            return dx * dx + dy * dy + dz * dz <= rangeSq;
        }

        @Override
        public double heuristic(int x, int y, int z) {
            return blockHeuristic(this.x - x, this.y - y, this.z - z);
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof GoalNear)) return false;
            GoalNear that = (GoalNear) o;
            return x == that.x && y == that.y && z == that.z && rangeSq == that.rangeSq;
        }

        @Override
        public int hashCode() {
            return 31 * (31 * (31 * x + y) + z) + Long.hashCode(rangeSq);
        }

        @Override
        public String toString() {
            return "GoalNear(" + x + "," + y + "," + z + ", r=" + (int) Math.sqrt(rangeSq) + ")";
        }
    }

    /**
     * 只排除眼睛与机器之间被完整方块封死的截面。如有缺口，交由站位射线进一步判断。
     * 调用前已限制到交互范围，最多检查几格宽的区域。
     */
    private static boolean separated(Goal.StopView world, int px, int py, int pz, int x, int y, int z) {
        if (world == null) return false;
        int x0 = Math.min(px,x), x1 = Math.max(px,x);
        int y0 = Math.min(py+1,y), y1 = Math.max(py+1,y);
        int z0 = Math.min(pz,z), z1 = Math.max(pz,z);
        floor: for (int h = y0+1; h < y1; h++) {
            for (int a = x0; a <= x1; a++) for (int b = z0; b <= z1; b++)
                if (!world.blocksSight(a,h,b)) continue floor;
            return true;
        }
        wallX: for (int a = x0+1; a < x1; a++) {
            for (int h = y0; h <= y1; h++) for (int b = z0; b <= z1; b++)
                if (!world.blocksSight(a,h,b)) continue wallX;
            return true;
        }
        wallZ: for (int b = z0+1; b < z1; b++) {
            for (int h = y0; h <= y1; h++) for (int a = x0; a <= x1; a++)
                if (!world.blocksSight(a,h,b)) continue wallZ;
            return true;
        }
        return false;
    }

    /**
     * 站在目标方块的合法交互距离内（正交相邻、对角相邻或略微偏上/偏下，绝不站在目标方块内部）。
     */
    public static final class GoalGetToBlock implements Goal {
        public final int x, y, z;

        @Override
        public boolean canStopAt(StopView world, int px, int py, int pz) {
            return Goal.super.canStopAt(world,px,py,pz) && !separated(world,px,py,pz,x,y,z);
        }

        public GoalGetToBlock(BlockPos3 pos) {
            this.x = pos.x;
            this.y = pos.y;
            this.z = pos.z;
        }

        @Override
        public boolean isInGoal(int x, int y, int z) {
            int dx = x - this.x;
            int dy = y - this.y;
            int dz = z - this.z;
            if (dx == 0 && dz == 0 && (dy == 0 || dy == -1)) {
                return false; // 不能站在目标方块内部
            }
            long horizSq = (long)dx * dx + (long)dz * dz;
            // 站在原版 1.7.10 视线触及距离内（距方块中心 <= 约 4.2 格）：
            // 支持站在地面触及头顶上方最高 5 格处（例如站在 y=4 触及 y=9 的 6 层蒸馏塔 5 号输出仓！）
            if (horizSq > 9 || dy < -5 || dy > 2) {
                return false;
            }
            double eyeDy = (y + 1.62D) - (this.y + 0.5D);
            double eyeDistSq = horizSq + eyeDy * eyeDy;
            return eyeDistSq <= 17.5D;
        }

        @Override
        public double heuristic(int x, int y, int z) {
            return blockHeuristic(this.x - x, this.y - y, this.z - z);
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof GoalGetToBlock)) return false;
            GoalGetToBlock that = (GoalGetToBlock) o;
            return x == that.x && y == that.y && z == that.z;
        }

        @Override
        public int hashCode() {
            return 31 * (31 * x + y) + z ^ 0x5A3C9E11;
        }

        @Override
        public String toString() {
            return "GoalGetToBlock(" + x + "," + y + "," + z + ")";
        }
    }

    /**
     * 直接站在与 {@code pos} 水平正交相邻的位置（水平曼哈顿距离为 1），
     * 确保通向目标方块表面的视线不会被相邻方块或墙壁遮挡。
     */
    public static final class GoalAdjacentBlock implements Goal {
        public final int x, y, z;

        @Override
        public boolean canStopAt(StopView world, int px, int py, int pz) {
            return Goal.super.canStopAt(world,px,py,pz) && !separated(world,px,py,pz,x,y,z);
        }

        public GoalAdjacentBlock(BlockPos3 pos) {
            this.x = pos.x;
            this.y = pos.y;
            this.z = pos.z;
        }

        @Override
        public boolean isInGoal(int x, int y, int z) {
            int adx = Math.abs(x - this.x);
            int adz = Math.abs(z - this.z);
            int dy = y - this.y;
            return (adx + adz == 1) && dy >= -4 && dy <= 1;
        }

        @Override
        public double heuristic(int x, int y, int z) {
            return blockHeuristic(this.x - x, this.y - y, this.z - z);
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof GoalAdjacentBlock)) return false;
            GoalAdjacentBlock that = (GoalAdjacentBlock) o;
            return x == that.x && y == that.y && z == that.z;
        }

        @Override
        public int hashCode() {
            return 31 * (31 * x + y) + z ^ 0x3C6EF372;
        }

        @Override
        public String toString() {
            return "GoalAdjacentBlock(" + x + "," + y + "," + z + ")";
        }
    }

    public static final class GoalXZ implements Goal {
        public final int x, z;

        public GoalXZ(int x, int z) {
            this.x = x;
            this.z = z;
        }

        @Override
        public boolean isInGoal(int x, int y, int z) {
            return this.x == x && this.z == z;
        }

        @Override
        public boolean allowsStoppingInDoorwayAt(int x, int y, int z) {
            return isInGoal(x, y, z);
        }

        @Override
        public double heuristic(int x, int y, int z) {
            return blockHeuristic(this.x - x, 0, this.z - z);
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof GoalXZ)) return false;
            GoalXZ that = (GoalXZ) o;
            return x == that.x && z == that.z;
        }

        @Override
        public int hashCode() {
            return 31 * x + z;
        }

        @Override
        public String toString() {
            return "GoalXZ(" + x + "," + z + ")";
        }
    }

    public static final class GoalComposite implements Goal {
        private final Goal[] goals;

        public GoalComposite(List<Goal> goals) {
            this.goals = goals != null ? goals.toArray(new Goal[0]) : new Goal[0];
        }

        public GoalComposite(Goal... goals) {
            this.goals = goals != null ? goals.clone() : new Goal[0];
        }

        public int size() {
            return goals.length;
        }

        @Override
        public boolean canStopAt(StopView world, int x, int y, int z) {
            for (Goal g : goals) {
                if (g != null && g.canStopAt(world,x,y,z)) return true;
            }
            return false;
        }

        @Override
        public boolean isInGoal(int x, int y, int z) {
            for (Goal g : goals) {
                if (g != null && g.isInGoal(x, y, z)) return true;
            }
            return false;
        }

        @Override
        public boolean allowsStoppingInDoorwayAt(int x, int y, int z) {
            for (Goal g : goals) {
                if (g != null && g.isInGoal(x, y, z) && g.allowsStoppingInDoorwayAt(x, y, z)) {
                    return true;
                }
            }
            return false;
        }

        @Override
        public double heuristic(int x, int y, int z) {
            double min = Double.POSITIVE_INFINITY;
            for (Goal g : goals) {
                if (g == null) continue;
                double h = g.heuristic(x, y, z);
                if (h < min) min = h;
            }
            return min;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof GoalComposite)) return false;
            GoalComposite that = (GoalComposite) o;
            return java.util.Arrays.equals(goals, that.goals);
        }

        @Override
        public int hashCode() {
            return java.util.Arrays.hashCode(goals);
        }

        @Override
        public String toString() {
            return "GoalComposite" + java.util.Arrays.toString(goals);
        }
    }
}
