package com.rtsforeman.legacy.features.mining.automation;

import com.rtsforeman.legacy.world.BlockPos3;
import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.Set;

/** 扫描实际方块；仅沿相邻目标矿向预测范围外追踪，整次勘探共用每 tick 的探测预算。 */
final class OrePocketSurvey {
    interface Probe { boolean regularOre(int x, int y, int z); }

    private static final int FOLLOW_MARGIN = 8;
    private final int west, east, north, south, bottom, top;
    private int x, y, z;
    private final Set<BlockPos3> regular = new HashSet<>();
    private final Set<BlockPos3> queued = new HashSet<>();
    private final ArrayDeque<BlockPos3> fringe = new ArrayDeque<>();
    BlockPos3 missing;

    OrePocketSurvey(int west, int east, int north, int south, int bottom, int top) {
        this.west = x = west;
        this.east = east;
        this.north = z = north;
        this.south = south;
        this.bottom = y = Math.max(1, bottom);
        this.top = Math.min(254, top);
    }

    boolean scan(int budget, Probe probe) {
        while (budget-- > 0) {
            if (z < south && west < east && bottom <= top) {
                if (probe.regularOre(x, y, z)) record(new BlockPos3(x, y, z));
                if (++y > top) {
                    y = bottom;
                    if (++x == east) {
                        x = west;
                        z++;
                    }
                }
            } else {
                BlockPos3 p = fringe.pollFirst();
                if (p == null) return true;
                if (probe.regularOre(p.x, p.y, p.z)) record(p);
            }
        }
        return (z >= south || west >= east || bottom > top) && fringe.isEmpty();
    }

    private void record(BlockPos3 ore) {
        regular.add(ore);
        if (inside(ore.x, ore.y, ore.z, -1)) return;
        for (int dx = -1; dx <= 1; dx++) {
            for (int dy = -1; dy <= 1; dy++) {
                for (int dz = -1; dz <= 1; dz++) {
                    BlockPos3 p = ore.offset(dx, dy, dz);
                    if (p.y >= 1 && p.y <= 254 && !inside(p.x, p.y, p.z, 0)
                            && inside(p.x, p.y, p.z, FOLLOW_MARGIN) && queued.add(p)) fringe.addLast(p);
                }
            }
        }
    }

    private boolean inside(int x, int y, int z, int margin) {
        return x >= west - margin && x < east + margin && z >= north - margin && z < south + margin
                && y >= bottom - margin && y <= top + margin;
    }

    int count() { return regular.size(); }

    VeinLayerCursor planRoute(BlockPos3 feet) {
        // 只把确认过的目标矿排进队列。夹石交给寻路器按需掘进，孤立矿也能成为目的地。
        return regular.isEmpty() ? null : new VeinLayerCursor(regular, feet);
    }
}
