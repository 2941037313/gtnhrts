package com.gtnhrts.baritone.api;

import com.gtnhrts.baritone.pathing.ActionCosts;

import java.util.List;

/**
 * Standard Baritone goal implementations (GoalBlock, GoalNear, GoalGetToBlock, GoalXZ, GoalComposite).
 */
public final class Goals {
    private Goals() {}

    public static Goal block(BlockPos3 pos) {
        return new GoalBlock(pos);
    }

    public static Goal near(BlockPos3 pos, int range) {
        return new GoalNear(pos, range);
    }

    public static Goal near(int x, int y, int z, int range) {
        return new GoalNear(new BlockPos3(x, y, z), range);
    }

    public static Goal xz(int x, int z) {
        return new GoalXZ(x, z);
    }

    public static Goal composite(List<Goal> goals) {
        return new GoalComposite(goals);
    }

    public static Goal getToBlock(BlockPos3 pos) {
        return new GoalGetToBlock(pos);
    }

    public static Goal placeBlock(BlockPos3 targetPos, net.minecraftforge.common.util.ForgeDirection preferredSide) {
        return new GoalPlaceBlock(targetPos, preferredSide);
    }

    /**
     * Pure idempotence check: true when BaritoneEngine is already calculating/pathing for an equal goal
     * with identical break/place permissions, so redundant {@code setGoalAndPath} calls do not cancel &amp; restart A*.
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
     * Stand within vanilla block-placement reach (<= 3.5 blocks) of {@code targetPos} while
     * strictly OUTSIDE {@code targetPos}'s column/hitbox so the player body never blocks placement.
     * When {@code preferredSide} is a horizontal facing, gently guides pathfinding toward that side
     * so looking at {@code targetPos} naturally orients GT machines toward {@code preferredSide}.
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
            return com.gtnhrts.projection.ProjectionMath.isInPlaceGoal(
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
        public final int rangeSq;

        public GoalNear(BlockPos3 pos, int range) {
            this.x = pos.x;
            this.y = pos.y;
            this.z = pos.z;
            this.rangeSq = range * range;
        }

        @Override
        public boolean isInGoal(int x, int y, int z) {
            int dx = x - this.x;
            int dy = y - this.y;
            int dz = z - this.z;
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
            return 31 * (31 * (31 * x + y) + z) + rangeSq;
        }

        @Override
        public String toString() {
            return "GoalNear(" + x + "," + y + "," + z + ", r=" + (int) Math.sqrt(rangeSq) + ")";
        }
    }

    /**
     * Stand within legitimate interaction reach of a target block (adjacent, diagonal-adjacent, or slightly below/above,
     * never inside the block itself).
     */
    public static final class GoalGetToBlock implements Goal {
        public final int x, y, z;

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
                return false; // cannot stand inside target block
            }
            int horizSq = dx * dx + dz * dz;
            // Stand within vanilla 1.7.10 eye reach (<= ~4.2 blocks to block center):
            // supports ground-level reach up to 5 blocks overhead (e.g. 6-layer Distillation Tower Output Hatch #5 at y=9 from y=4!)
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
     * Stand directly cardinally adjacent to {@code pos} (Manhattan distance 1 horizontally)
     * so line-of-sight to the target block face cannot be obstructed by neighboring blocks or walls.
     */
    public static final class GoalAdjacentBlock implements Goal {
        public final int x, y, z;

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
        public boolean isInGoal(int x, int y, int z) {
            for (Goal g : goals) {
                if (g != null && g.isInGoal(x, y, z)) return true;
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
