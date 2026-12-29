package com.gtnhrts.building.construction;

import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.world.BlockPos3;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** S2 顶棚规划：跳过已有方块、跳过原因、材料选择与支撑前沿。 */
class RoofPlannerTest {
    /** 3×3 的选区，Y 60..70。 */
    private static final AreaBox BOX = new AreaBox(0, 60, 0, 2, 70, 2);
    private static final int ROOF_Y = 68;
    private static final ItemKey COBBLE = FlattenPlanner.DEFAULT_FILL_ITEMS.get(0);
    private static final ItemKey DIRT = FlattenPlanner.DEFAULT_FILL_ITEMS.get(1);
    private static final ItemKey STONE = FlattenPlanner.DEFAULT_FILL_ITEMS.get(2);

    private static Map<ItemKey, Integer> stock(Object... pairs) {
        Map<ItemKey, Integer> out = new LinkedHashMap<>();
        for (int i = 0; i + 1 < pairs.length; i += 2) out.put((ItemKey) pairs[i], (Integer) pairs[i + 1]);
        return out;
    }

    private static boolean containsPos(List<BlockPos3> list, int x, int y, int z) {
        return list.contains(new BlockPos3(x, y, z));
    }

    @Test
    void emptyAirLayerNeedsEveryColumnAndReportsCurrentSupport() {
        TestBuildWorld world = new TestBuildWorld().floor(0, 2, 0, 2, 62);
        world.solid(-1, ROOF_Y, 0); // 只让 (0,68,0) 有相邻支撑
        RoofPlanner.Plan plan = RoofPlanner.plan(world, BOX, ROOF_Y, COBBLE, 9);
        assertTrue(plan.isValid());
        assertTrue(plan.needsWork());
        assertEquals(9, plan.needed());
        assertEquals(9, plan.place.size());
        assertEquals(0, plan.skippedCount());
        assertEquals(1, plan.supported);
        assertEquals(9, plan.available);
        assertTrue(plan.materialEnough());
        assertEquals(BOX, plan.box);
        assertEquals(ROOF_Y, plan.roofY);
        assertEquals(COBBLE, plan.item);
        // 稳定顺序：x 升序、z 升序
        assertEquals(new BlockPos3(0, ROOF_Y, 0), plan.place.get(0));
        assertEquals(new BlockPos3(0, ROOF_Y, 1), plan.place.get(1));
        assertEquals(new BlockPos3(2, ROOF_Y, 2), plan.place.get(8));
    }

    @Test
    void existingBlocksAreSkippedAndNeverReplaced() {
        TestBuildWorld world = new TestBuildWorld()
                .solid(0, ROOF_Y, 0)
                .cover(1, ROOF_Y, 0)
                .liquid(2, ROOF_Y, 0)
                .bedrock(0, ROOF_Y, 1);
        RoofPlanner.Plan plan = RoofPlanner.plan(world, BOX, ROOF_Y, COBBLE, 100);
        assertTrue(plan.isValid());
        assertEquals(5, plan.needed());
        assertEquals(4, plan.skippedCount());
        assertEquals(1, plan.skipCounts.get(RoofPlanner.SkipReason.LIQUID).intValue());
        assertEquals(3, plan.skipCounts.get(RoofPlanner.SkipReason.OCCUPIED).intValue());
        assertEquals(1, plan.blockedCount());
        for (int[] taken : new int[][]{{0, 0}, {1, 0}, {2, 0}, {0, 1}}) {
            int x = taken[0], z = taken[1];
            assertFalse(containsPos(plan.place, x, ROOF_Y, z), "already occupied column must not be placed again");
            assertFalse(containsPos(plan.place, x, ROOF_Y - 1, z), "roof only touches its own Y layer");
        }
        assertTrue(containsPos(plan.place, 1, ROOF_Y, 1));
        assertTrue(plan.blockedSummary().contains(RoofPlanner.SkipReason.LIQUID.label()));
        assertFalse(plan.blockedSummary().contains(RoofPlanner.SkipReason.OCCUPIED.label()));
        assertTrue(plan.skipSummary().contains(RoofPlanner.SkipReason.OCCUPIED.label()));
        assertNotNull(plan.summary());
        assertFalse(plan.summary().isEmpty());
    }

    @Test
    void protectedAndUnloadedColumnsAreSkippedWithWarnings() {
        TestBuildWorld world = new TestBuildWorld().protect(0, ROOF_Y, 0);
        RoofPlanner.Plan plan = RoofPlanner.plan(world, BOX, ROOF_Y, COBBLE, 100);
        assertTrue(plan.isValid());
        assertEquals(8, plan.needed());
        assertEquals(1, plan.skipCounts.get(RoofPlanner.SkipReason.PROTECTED).intValue());
        assertFalse(containsPos(plan.place, 0, ROOF_Y, 0));
        assertEquals(1, plan.blockedCount());
        assertTrue(plan.warnings.stream().anyMatch(w -> w != null && w.contains(RoofPlanner.SkipReason.PROTECTED.label())));

        TestBuildWorld unloaded = new TestBuildWorld().loaded(false);
        RoofPlanner.Plan u = RoofPlanner.plan(unloaded, BOX, ROOF_Y, COBBLE, 100);
        assertTrue(u.isValid());
        assertEquals(0, u.needed());
        assertEquals(9, u.skipCounts.get(RoofPlanner.SkipReason.UNLOADED).intValue());
        assertEquals(9, u.blockedCount());
        assertFalse(u.warnings.isEmpty());
        assertFalse(u.blockedSummary().isEmpty());
    }

    @Test
    void heightOutsideAreaOrWorldIsInvalid() {
        TestBuildWorld world = new TestBuildWorld();
        for (int bad : new int[]{59, 71, -1, 256}) {
            RoofPlanner.Plan plan = RoofPlanner.plan(world, BOX, bad, COBBLE, 100);
            assertFalse(plan.isValid(), "roof y=" + bad + " must be rejected");
            assertEquals(0, plan.needed());
            assertFalse(plan.warnings.isEmpty());
            assertFalse(plan.needsWork());
        }
        assertTrue(RoofPlanner.plan(world, BOX, 60, COBBLE, 100).isValid(), "minY is inside the area");
        assertTrue(RoofPlanner.plan(world, BOX, 70, COBBLE, 100).isValid(), "maxY is inside the area");
        assertThrows(IllegalArgumentException.class, () -> RoofPlanner.plan(null, BOX, ROOF_Y, COBBLE, 1));
        assertThrows(IllegalArgumentException.class, () -> RoofPlanner.plan(world, null, ROOF_Y, COBBLE, 1));
        assertThrows(IllegalArgumentException.class, () -> RoofPlanner.plan(world, BOX, ROOF_Y, (ItemKey) null, 1));
    }

    @Test
    void materialShortageIsReportedAndZeroIsClamped() {
        TestBuildWorld world = new TestBuildWorld();
        RoofPlanner.Plan shortPlan = RoofPlanner.plan(world, BOX, ROOF_Y, COBBLE, 8);
        assertFalse(shortPlan.materialEnough());
        assertEquals(8, shortPlan.available);
        assertTrue(shortPlan.warnings.stream().anyMatch(w -> w != null && w.contains(COBBLE.displayName)));

        RoofPlanner.Plan exact = RoofPlanner.plan(world, BOX, ROOF_Y, COBBLE, 9);
        assertTrue(exact.materialEnough());

        RoofPlanner.Plan negative = RoofPlanner.plan(world, BOX, ROOF_Y, COBBLE, -5);
        assertFalse(negative.materialEnough());
        assertEquals(0, negative.available);
    }

    @Test
    void autoSelectionPrefersAnItemWithEnoughStockThenTheMostStocked() {
        TestBuildWorld world = new TestBuildWorld();
        RoofPlanner.Plan dirt = RoofPlanner.plan(world, BOX, ROOF_Y, "", stock(COBBLE, 3, DIRT, 20, STONE, 1));
        assertEquals(DIRT, dirt.item);
        assertTrue(dirt.materialEnough());
        assertEquals(20, dirt.available);

        // 都不够 9 个 → 选库存最多的（圆石 2）
        RoofPlanner.Plan best = RoofPlanner.plan(world, BOX, ROOF_Y, "", stock(COBBLE, 2, DIRT, 1, STONE, 0));
        assertEquals(COBBLE, best.item);
        assertFalse(best.materialEnough());

        // 明确指定 → 即便不够也用指定材料；无效指定 → 回退自动并给 warning
        RoofPlanner.Plan stone = RoofPlanner.plan(world, BOX, ROOF_Y, "minecraft:stone",
                stock(COBBLE, 99, DIRT, 99, STONE, 2));
        assertEquals(STONE, stone.item);
        assertEquals(2, stone.available);
        assertFalse(stone.materialEnough());

        RoofPlanner.Plan bogus = RoofPlanner.plan(world, BOX, ROOF_Y, "minecraft:glowstone",
                stock(COBBLE, 99));
        assertEquals(COBBLE, bogus.item);
        assertTrue(bogus.warnings.stream().anyMatch(w -> w != null && w.contains("minecraft:glowstone")));

        // 没有任何库存时仍按默认顺序给第一种材料
        RoofPlanner.Plan none = RoofPlanner.plan(world, BOX, ROOF_Y, (String) null, stock());
        assertEquals(COBBLE, none.item);
        assertEquals(0, none.available);
        assertFalse(none.materialEnough());
    }

    @Test
    void allOccupiedLayerIsValidButNeedsNothing() {
        TestBuildWorld world = new TestBuildWorld();
        for (int x = 0; x <= 2; x++) {
            for (int z = 0; z <= 2; z++) world.solid(x, ROOF_Y, z);
        }
        RoofPlanner.Plan plan = RoofPlanner.plan(world, BOX, ROOF_Y, COBBLE, 0);
        assertTrue(plan.isValid());
        assertFalse(plan.needsWork());
        assertEquals(0, plan.needed());
        assertEquals(9, plan.skipCounts.get(RoofPlanner.SkipReason.OCCUPIED).intValue());
        assertEquals(0, plan.blockedCount());
        assertTrue(plan.materialEnough());
        assertTrue(plan.supported == 0);

        // 整层都是液体：没得铺，但要显式报 skipped
        TestBuildWorld liquid = new TestBuildWorld();
        for (int x = 0; x <= 2; x++) {
            for (int z = 0; z <= 2; z++) liquid.liquid(x, ROOF_Y, z);
        }
        RoofPlanner.Plan l = RoofPlanner.plan(liquid, BOX, ROOF_Y, COBBLE, 0);
        assertTrue(l.isValid());
        assertEquals(0, l.needed());
        assertEquals(9, l.blockedCount());
    }

    @Test
    void supportedFrontierAdvancesAsBlocksArePlaced() {
        TestBuildWorld world = new TestBuildWorld();
        for (int z = 0; z <= 2; z++) world.solid(-1, ROOF_Y, z); // 左侧一堵墙
        RoofPlanner.Plan plan = RoofPlanner.plan(world, BOX, ROOF_Y, COBBLE, 9);
        assertEquals(9, plan.needed());
        assertEquals(3, plan.supported);

        List<BlockPos3> first = RoofPlanner.supportedBatch(world, plan.place, 64);
        assertEquals(3, first.size());
        for (BlockPos3 p : first) {
            assertEquals(0, p.x);
            assertEquals(ROOF_Y, p.y);
        }
        assertEquals(2, RoofPlanner.supportedBatch(world, plan.place, 2).size());

        // 铺好第一列 → 第二列成为新的支撑前沿
        for (BlockPos3 p : first) world.solid(p.x, p.y, p.z);
        RoofPlanner.Plan next = RoofPlanner.plan(world, BOX, ROOF_Y, COBBLE, 9);
        assertEquals(6, next.needed());
        assertEquals(3, next.supported);
        List<BlockPos3> second = RoofPlanner.supportedBatch(world, next.place, 64);
        assertEquals(3, second.size());
        for (BlockPos3 p : second) assertEquals(1, p.x);

        // 铺完第二列 → 第三列
        for (BlockPos3 p : second) world.solid(p.x, p.y, p.z);
        RoofPlanner.Plan last = RoofPlanner.plan(world, BOX, ROOF_Y, COBBLE, 9);
        assertEquals(3, last.needed());
        assertEquals(3, last.supported);
        List<BlockPos3> third = RoofPlanner.supportedBatch(world, last.place, 64);
        for (BlockPos3 p : third) world.solid(p.x, p.y, p.z);
        RoofPlanner.Plan done = RoofPlanner.plan(world, BOX, ROOF_Y, COBBLE, 9);
        assertEquals(0, done.needed());
        assertTrue(RoofPlanner.supportedBatch(world, done.place, 64).isEmpty());
    }

    @Test
    void floatingLayerHasNoStartCellAndWarns() {
        TestBuildWorld world = new TestBuildWorld().floor(0, 2, 0, 2, 62); // 地面在 62，离顶棚 6 格
        RoofPlanner.Plan plan = RoofPlanner.plan(world, BOX, ROOF_Y, COBBLE, 9);
        assertEquals(9, plan.needed());
        assertEquals(0, plan.supported);
        assertTrue(RoofPlanner.supportedBatch(world, plan.place, 64).isEmpty());
        assertFalse(plan.warnings.isEmpty());
        // 墙从下方接到顶棚高度就起头了
        world.solid(-1, ROOF_Y, 1);
        assertEquals(1, RoofPlanner.plan(world, BOX, ROOF_Y, COBBLE, 9).supported);
    }

    @Test
    void isSupportedChecksAllSixNeighboursAndDefaultRoofYIsAreaTop() {
        TestBuildWorld world = new TestBuildWorld();
        BlockPos3 cell = new BlockPos3(5, 68, 5);
        assertFalse(RoofPlanner.isSupported(world, cell));
        world.solid(5, 67, 5);
        assertTrue(RoofPlanner.isSupported(world, cell), "support below");
        world.remove(5, 67, 5);
        world.solid(6, 68, 5);
        assertTrue(RoofPlanner.isSupported(world, cell), "horizontal support counts too");
        world.remove(6, 68, 5);
        world.cover(5, 67, 5);
        assertFalse(RoofPlanner.isSupported(world, cell), "a replaceable cover is not solid support");
        assertFalse(RoofPlanner.isSupported(null, cell));
        assertFalse(RoofPlanner.isSupported(world, null));
        assertTrue(RoofPlanner.supportedBatch(world, List.of(cell), 64).isEmpty());
        assertTrue(RoofPlanner.supportedBatch(world, null, 64).isEmpty());

        assertEquals(70, RoofPlanner.defaultRoofY(BOX));
        assertEquals(0, RoofPlanner.defaultRoofY(null));
        List<BlockPos3> needed = new ArrayList<>();
        needed.add(cell);
        assertTrue(RoofPlanner.supportedBatch(world, needed, 0).isEmpty());
    }
}
