package com.rtsforeman.legacy.features.mining.seedcracker;

import com.rtsforeman.legacy.features.mining.seedcracker.SeedObservations.StructureObs;
import com.rtsforeman.legacy.features.mining.seedcracker.SeedObservations.StructureType;

/** 资源世界可以沿用地表生成器，但维度号和种子仍彼此独立。 */
final class VillageSurvey {
    private VillageSurvey() {}

    static boolean surface(int dimension, String generationName) {
        return dimension == 0 || "Overworld".equalsIgnoreCase(generationName);
    }

    static StructureObs start(int cx, int cz, int[] grid, boolean classicWell) {
        if (classicWell || grid[0] == 0) return new StructureObs(StructureType.VILLAGE, cx, cz);
        return new StructureObs(StructureType.GTNH_VILLAGE, cx, cz, grid[1], grid[2]);
    }

    enum Part { WATER, MASONRY, POST, OTHER }
    interface Column {
        Part at(int x, int y, int z);
    }

    // 原版起始井的 2×2 水柱在区块局部坐标 4..5，井盖比水面高四格。
    // 沿固定列找井，不依赖地表高度，树冠、积雪和屋顶不会改变起始区块。
    static int classicWellY(Column blocks, int top) {
        for (int y = Math.min(251, top); y >= 7; y--) {
            if (blocks.at(4, y, 4) != Part.WATER || blocks.at(4, y + 1, 4) == Part.WATER) continue;
            int water = 0, roof = 0, posts = 0, walls = 0;
            for (int x = 4; x <= 5; x++) {
                for (int z = 4; z <= 5; z++) {
                    if (blocks.at(x, y, z) == Part.WATER && blocks.at(x, y - 2, z) == Part.WATER
                            && blocks.at(x, y - 7, z) == Part.WATER) water++;
                    if (blocks.at(x, y + 4, z) == Part.MASONRY) roof++;
                    if (blocks.at(x == 4 ? 3 : 6, y + 2, z == 4 ? 3 : 6) == Part.POST) posts++;
                }
                if (blocks.at(3, y, x) == Part.MASONRY) walls++;
                if (blocks.at(6, y, x) == Part.MASONRY) walls++;
                if (blocks.at(x, y, 3) == Part.MASONRY) walls++;
                if (blocks.at(x, y, 6) == Part.MASONRY) walls++;
            }
            if (water == 4 && walls >= 7 && (roof >= 3 || posts >= 3)) return y;
        }
        return -1;
    }
}
