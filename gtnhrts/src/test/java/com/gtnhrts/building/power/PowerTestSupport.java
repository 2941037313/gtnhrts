package com.gtnhrts.building.power;

import com.gtnhrts.world.BlockPos3;

import java.util.Arrays;
import java.util.Collections;

/** S4 供电测试的小工具（构建网格/线缆/需求）。 */
final class PowerTestSupport {
    private PowerTestSupport() {}

    static BlockPos3 p(int x, int y, int z) {
        return new BlockPos3(x, y, z);
    }

    /** 32V 1A loss1 绝缘锡线（测试主用）。 */
    static final CableSpec TIN = new CableSpec("tin:cableGt01", 32, 1, 1, true);
    /** 32V 4A loss1 绝缘粗线（共享干线用）。 */
    static final CableSpec COPPER4 = new CableSpec("copper:cableGt04", 32, 4, 1, true);
    /** 128V 1A loss1 绝缘 MV 线。 */
    static final CableSpec GOLD = new CableSpec("gold:cableGt01", 128, 1, 1, true);
    /** 32V 1A loss1 裸线（不可用）。 */
    static final CableSpec TIN_BARE = new CableSpec("tin:wireGt01", 32, 1, 1, false);

    static CableCatalog tinOnly() {
        return CableCatalog.of(Collections.singletonList(TIN));
    }

    static CableCatalog tinAndCopper4() {
        return CableCatalog.of(Arrays.asList(TIN, COPPER4));
    }

    /** 全 OPEN 的盒子（inclusive 坐标）。 */
    static PowerGrid.Builder openBox(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
        return PowerGrid.box(minX, minY, minZ, maxX, maxY, maxZ).fill(PowerGrid.OPEN);
    }

    static PowerGrid.Builder area(int radius) {
        return openBox(-radius, -radius, -radius, radius, radius, radius);
    }

    static PowerDemand lv(BlockPos3 sink, long euPerTick) {
        return PowerDemand.ofEut(sink, "machine", 1, euPerTick, "test");
    }

    static SourceCandidate source(BlockPos3 pos, int voltage, int amps) {
        return SourceCandidate.of(pos, SourceCandidate.Kind.GENERATOR, voltage, amps);
    }
}
