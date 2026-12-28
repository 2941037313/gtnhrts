package com.gtnhrts.features.mining.automation;

import com.gtnhrts.navigation.api.Goal;
import com.gtnhrts.navigation.api.Goals;
import com.gtnhrts.world.BlockPos3;
/** 水平边界左闭右开，高度包含上下两层。区域在后台寻路期间保持不变。 */
public record MiningArea(int west, int east, int north, int south, int bottom, int top) {
    public boolean contains(int x, int y, int z) {
        return x >= west && x < east && z >= north && z < south && y >= bottom && y <= top;
    }

    double distanceSq(BlockPos3 pos) {
        double dx = Math.max(0, Math.max(west - pos.x, pos.x - (east - 1)));
        double dz = Math.max(0, Math.max(north - pos.z, pos.z - (south - 1)));
        double dy = Math.max(0, Math.max(bottom - pos.y, pos.y - top));
        return dx * dx + dy * dy + dz * dz;
    }

    MiningArea breakBounds(int highestAccessY) {
        return withHeights(top, Math.min(255, Math.max(top + 1, highestAccessY)));
    }

    MiningArea shaftBreakBounds(BlockPos3 feet, BlockPos3 landing) {
        // 只在进入采面前按本段楼梯放行，破除脚部与头部的岩石。
        return withHeights(Math.min(feet.y, landing.y), Math.min(255, Math.max(feet.y, landing.y) + 1));
    }

    Goal keepAboveFloor(Goal goal) {
        return new LayerGoal(goal, top);
    }

    private record LayerGoal(Goal goal, int floor) implements Goal {
        public BlockPos3 approachFrom(BlockPos3 start) { return Goals.approach(goal, start); }

        public boolean allowsStep(int fromY, int toY) {
            return (toY >= floor || toY >= fromY) && goal.allowsStep(fromY, toY);
        }

        public boolean isInGoal(int x, int y, int z) { return goal.isInGoal(x, y, z); }
        public double heuristic(int x, int y, int z) { return goal.heuristic(x, y, z); }
    }

    MiningArea withHeights(int floor, int ceiling) {
        return new MiningArea(west, east, north, south, floor, ceiling);
    }
}
