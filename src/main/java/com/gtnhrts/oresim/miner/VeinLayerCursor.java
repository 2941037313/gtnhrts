package com.gtnhrts.oresim.miner;

import com.gtnhrts.baritone.api.BlockPos3;
import java.util.BitSet;
import java.util.function.Predicate;

/** 记录当前层待检查的格子。实际站位决定下一块的位置，复查仍覆盖整个矿脉边界。 */
final class VeinLayerCursor {
    private final int west, north, width, depth, bottom;
    private final BitSet pending;
    private final BitSet deferred = new BitSet();
    private BlockPos3 blocked;
    private int y;
    private BlockPos3 current;
    private boolean changed;

    VeinLayerCursor(int west, int east, int north, int south, int bottom, int top, BlockPos3 feet) {
        this.west = west;
        this.north = north;
        width = Math.max(0, east - west);
        depth = Math.max(0, south - north);
        this.bottom = Math.max(1, bottom);
        y = Math.min(255, top);
        pending = new BitSet(width * depth);
        pending.set(0, width * depth);
        chooseNearest(feet);
    }

    BlockPos3 current() { return current; }

    BlockPos3 blocked() { return blocked; }

    void defer(BlockPos3 feet) {
        deferred.set(index(current.x, current.z));
        advance(false, feet);
    }

    void advance(boolean mined, BlockPos3 feet) {
        pending.clear(index(current.x, current.z));
        changed |= mined;
        if (pending.isEmpty()) {
            if (!changed && !deferred.isEmpty()) {
                int cell = deferred.nextSetBit(0);
                blocked = new BlockPos3(west + cell % width, y, north + cell / width);
                current = null;
                return;
            }
            if (!changed) y--;
            changed = false;
            deferred.clear();
            if (y >= bottom) pending.set(0, width * depth);
        }
        chooseNearest(feet);
    }

    private int index(int x, int z) { return (z - north) * width + x - west; }

    private void chooseNearest(BlockPos3 feet) {
        current = null;
        if (y < bottom || pending.isEmpty()) return;
        int x = Math.max(west, Math.min(west + width - 1, feet.x));
        double best = Double.POSITIVE_INFINITY;
        for (int z = north; z < north + depth; z++) {
            int column = index(x, z);
            int left = pending.previousSetBit(column);
            int right = pending.nextSetBit(column);
            int first = index(west, z);
            int nearest = right;
            if (left >= first && (right < 0 || right >= first + width || column - left <= right - column)) nearest = left;
            if (nearest < first || nearest >= first + width) continue;
            int nx = west + nearest - first;
            double dx = nx - (double) feet.x, dz = z - (double) feet.z;
            double distance = dx * dx + dz * dz;
            if (distance < best || (distance == best && z == feet.z)) {
                current = new BlockPos3(nx, y, z);
                best = distance;
            }
        }
    }

    /** 原选点隔墙时，先处理同层能直接命中的方块；被替换的目标仍在 pending 内。 */
    boolean preferReachable(BlockPos3 feet, int radius, Predicate<BlockPos3> reachable) {
        if (current == null || Math.abs(feet.y - y) > radius + 1) return false;
        BlockPos3 best = null;
        double bestDistance = Double.POSITIVE_INFINITY;
        for (int z = Math.max(north, feet.z - radius); z < Math.min(north + depth, feet.z + radius + 1); z++) {
            for (int x = Math.max(west, feet.x - radius); x < Math.min(west + width, feet.x + radius + 1); x++) {
                if (!pending.get(index(x,z)) || (x == current.x && z == current.z)) continue;
                BlockPos3 pos = new BlockPos3(x, y, z);
                double distance = feet.distSq(pos);
                if (distance < bestDistance && reachable.test(pos)) {
                    bestDistance = distance;
                    best = pos;
                }
            }
        }
        if (best == null) return false;
        current = best;
        return true;
    }
}
