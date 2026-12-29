package com.gtnhrts.building.power;

import com.gtnhrts.world.BlockPos3;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** L 形折线候选：6 轴序 × 两端、至多 2 个拐弯、去重、每步正交相邻、含首尾。 */
class LShapeRouterTest {
    @Test
    void genericDisplacementYieldsSixDistinctAtMostTwoBendPaths() {
        BlockPos3 a = new BlockPos3(0, 0, 0);
        BlockPos3 b = new BlockPos3(2, 3, 4);
        List<List<BlockPos3>> cands = LShapeRouter.candidates(a, b);
        // 6 个轴排列 × 正反两个方向枚举；反走再反转得到的轴序与正向 6 种重合 → 去重后 6 条
        assertEquals(6, cands.size());
        Set<String> keys = new HashSet<>();
        for (List<BlockPos3> path : cands) {
            assertEquals(a, path.get(0));
            assertEquals(b, path.get(path.size() - 1));
            // 单调最短：格数 = 曼哈顿距离 + 1
            assertEquals(2 + 3 + 4 + 1, path.size());
            // 每步 6-邻接，无重复格
            Set<BlockPos3> seen = new HashSet<>();
            for (int i = 0; i < path.size(); i++) {
                assertTrue(seen.add(path.get(i)), "path repeats a cell");
                if (i > 0) assertEquals(1, path.get(i - 1).manhattan(path.get(i)));
            }
            assertTrue(LShapeRouter.turns(path) <= 2, "L 形最多 2 个拐弯");
            keys.add(path.toString());
        }
        assertEquals(6, keys.size(), "candidates must be de-duplicated");
        // 至少包含一条 X→Y→Z 的典型折线
        assertTrue(hasPath(cands, 0, 0, 0, 1, 0, 0, 2, 0, 0, 2, 1, 0, 2, 2, 0, 2, 3, 0,
                2, 3, 1, 2, 3, 2, 2, 3, 3, 2, 3, 4));
    }

    @Test
    void allPathsStayInsideTheBoundingBoxAndMatchAxisOrders() {
        BlockPos3 a = new BlockPos3(5, -2, 1);
        BlockPos3 b = new BlockPos3(3, 2, 4);
        List<List<BlockPos3>> cands = LShapeRouter.candidates(a, b);
        assertEquals(6, cands.size());
        for (List<BlockPos3> path : cands) {
            for (int i = 0; i < path.size(); i++) {
                BlockPos3 c = path.get(i);
                assertTrue(c.x >= 3 && c.x <= 5 && c.y >= -2 && c.y <= 2 && c.z >= 1 && c.z <= 4);
                if (i > 0) {
                    BlockPos3 prev = path.get(i - 1);
                    int changed = (prev.x != c.x ? 1 : 0) + (prev.y != c.y ? 1 : 0) + (prev.z != c.z ? 1 : 0);
                    assertEquals(1, changed);
                }
            }
            assertTrue(LShapeRouter.turns(path) <= 2);
        }
    }

    @Test
    void collinearDisplacementHasSingleUniquePath() {
        BlockPos3 a = new BlockPos3(0, 0, 0);
        BlockPos3 b = new BlockPos3(4, 0, 0);
        List<List<BlockPos3>> cands = LShapeRouter.candidates(a, b);
        assertEquals(1, cands.size());
        assertEquals(5, cands.get(0).size());
        assertEquals(0, LShapeRouter.turns(cands.get(0)));
    }

    @Test
    void singleAxisDifferingGivesFewerUniquePaths() {
        BlockPos3 a = new BlockPos3(0, 0, 0);
        BlockPos3 b = new BlockPos3(2, 0, 3);
        List<List<BlockPos3>> cands = LShapeRouter.candidates(a, b);
        // 两个轴有位移：轴序 X,Z / Z,X → 去重后 2 条不同折线
        assertEquals(2, cands.size());
        for (List<BlockPos3> path : cands) {
            assertEquals(2 + 3 + 1, path.size());
            assertTrue(LShapeRouter.turns(path) <= 1);
        }
    }

    @Test
    void turnsCountsDirectionChanges() {
        List<BlockPos3> zig = java.util.Arrays.asList(new BlockPos3(0, 0, 0), new BlockPos3(1, 0, 0),
                new BlockPos3(1, 0, 1), new BlockPos3(2, 0, 1), new BlockPos3(2, 1, 1));
        assertEquals(3, LShapeRouter.turns(zig));
        assertEquals(0, LShapeRouter.turns(java.util.Collections.singletonList(new BlockPos3(0, 0, 0))));
        assertEquals(0, LShapeRouter.turns(java.util.Arrays.asList(new BlockPos3(0, 0, 0), new BlockPos3(1, 0, 0))));
    }

    private static boolean hasPath(List<List<BlockPos3>> cands, int... flat) {
        for (List<BlockPos3> path : cands) {
            if (path.size() * 3 != flat.length) continue;
            boolean match = true;
            for (int i = 0; i < path.size(); i++) {
                BlockPos3 c = path.get(i);
                if (c.x != flat[i * 3] || c.y != flat[i * 3 + 1] || c.z != flat[i * 3 + 2]) {
                    match = false;
                    break;
                }
            }
            if (match) return true;
        }
        return false;
    }
}
