package com.gtnhrts.oresim.miner;

import com.gtnhrts.baritone.api.BlockPos3;
import java.util.HashSet;
import java.util.Set;

/** 分批读取矿脉范围。相邻矿在开挖前一次登记，挖掉第一块后最后一块仍属于原矿簇。 */
final class OrePocketSurvey {
    interface Probe { boolean regularOre(int x, int y, int z); }

    private final int west, east, north, south, bottom, top;
    private int x, y, z;
    private final Set<BlockPos3> regular = new HashSet<>();
    final Set<BlockPos3> clustered = new HashSet<>();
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
        while (budget-- > 0 && z < south && west < east && bottom <= top) {
            if (probe.regularOre(x, y, z)) {
                BlockPos3 ore = new BlockPos3(x, y, z);
                for (int dx = -1; dx <= 1; dx++) {
                    for (int dy = -1; dy <= 1; dy++) {
                        for (int dz = -1; dz <= 1; dz++) {
                            BlockPos3 neighbour = ore.offset(dx, dy, dz);
                            if (regular.contains(neighbour)) {
                                clustered.add(neighbour);
                                clustered.add(ore);
                            }
                        }
                    }
                }
                regular.add(ore);
            }
            if (++y > top) {
                y = bottom;
                if (++x == east) {
                    x = west;
                    z++;
                }
            }
        }
        return z >= south || west >= east || bottom > top;
    }

    VeinLayerCursor planRoute(BlockPos3 feet) {
        Set<BlockPos3> targets = new HashSet<>();
        for (BlockPos3 ore : clustered) {
            // 只清矿簇周围一格和头顶一层，不把两簇之间的荒石算成采面。
            for (int x = Math.max(west, ore.x - 1); x < Math.min(east, ore.x + 2); x++) {
                for (int z = Math.max(north, ore.z - 1); z < Math.min(south, ore.z + 2); z++) {
                    targets.add(new BlockPos3(x, ore.y, z));
                    targets.add(new BlockPos3(x, ore.y + 1, z));
                }
            }
        }
        return targets.isEmpty() ? null : new VeinLayerCursor(targets, feet);
    }
}
