package com.gtnhrts.oresim.miner;

import com.gtnhrts.baritone.api.BlockPos3;
import com.gtnhrts.baritone.api.Goal;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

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

    /** 全矿脉先比较剩余最高层，再比较该高度下各采区到玩家的距离。 */
    static MiningArea takeNextLayer(List<MiningArea> pending, BlockPos3 feet) {
        MiningArea next = Collections.min(pending, Comparator.comparingInt(MiningArea::top).reversed()
                .thenComparingDouble(candidate -> candidate.distanceSq(feet))
                .thenComparingInt(MiningArea::west).thenComparingInt(MiningArea::north));
        pending.remove(next);
        if (next.bottom < next.top) pending.add(next.withHeights(next.bottom, next.top - 1));
        return next.withHeights(next.top, next.top);
    }

    MiningArea breakBounds(int highestAccessY) {
        return withHeights(top, Math.min(255, Math.max(top + 1, highestAccessY)));
    }

    Goal keepAboveFloor(Goal goal) {
        return new LayerGoal(goal, top);
    }

    private record LayerGoal(Goal goal, int floor) implements Goal {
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
