package com.gtnhrts.building.construction;

import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.world.BlockPos3;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FlattenPlannerTest {
    private static final ItemKey COBBLE = ItemKey.of("minecraft:cobblestone", 0, "Cobblestone");
    private static final ItemKey DIRT = ItemKey.of("minecraft:dirt", 0, "Dirt");
    private static final ItemKey STONE = ItemKey.of("minecraft:stone", 0, "Stone");

    /** 0..4 x 0..2, y 60..70：9 个有效列（众数 64）+ 6 个各原因跳过列。 */
    private static TestBuildWorld unevenWorld() {
        TestBuildWorld w = new TestBuildWorld();
        // (0,0): 地表 66（需挖 65,66）
        w.solid(0, 64, 0).solid(0, 65, 0).solid(0, 66, 0);
        // (1,0): 地表 64 + 草(65)（只需清覆盖物）
        w.solid(1, 64, 0).cover(1, 65, 0);
        // (2,0): 地表 62（需填 63,64）
        w.solid(2, 62, 0);
        // (3,0): 水在 64（液体列跳过）
        w.solid(3, 62, 0).liquid(3, 64, 0);
        // (4,0): 箱子在 65（TE 列跳过）
        w.solid(4, 64, 0).chest(4, 65, 0);
        // (0,1): 基岩（不可破坏跳过）
        w.bedrock(0, 64, 1);
        // (1,1): 受保护方块（跳过）
        w.solid(1, 64, 1).protectedAt(1, 65, 1);
        // (2,1): 玩家站在 65
        w.solid(2, 64, 1).player(2, 65, 1);
        // (3,1): 什么都没有（无地表跳过）
        // (4,1): 64 常规
        w.solid(4, 64, 1);
        // z=2: 5 列 64 常规
        for (int x = 0; x <= 4; x++) w.solid(x, 64, 2);
        return w;
    }

    private static Map<ItemKey, Integer> stock(Object... pairs) {
        Map<ItemKey, Integer> out = new LinkedHashMap<>();
        for (int i = 0; i + 1 < pairs.length; i += 2) {
            out.put((ItemKey) pairs[i], (Integer) pairs[i + 1]);
        }
        return out;
    }

    private static AreaBox unevenBox() {
        return new AreaBox(0, 60, 0, 4, 70, 2);
    }

    @Test
    void sampleDetectsSurfacesSkipsAndStatistics() {
        TerrainSampler.Sample s = TerrainSampler.sample(unevenWorld(), unevenBox());
        assertEquals(15, s.totalColumns());
        assertEquals(9, s.validCount());
        assertEquals(6, s.skippedCount());
        assertEquals(64, s.modeSurfaceY);
        assertEquals(64, s.medianSurfaceY);
        assertEquals(62, s.minSurfaceY);
        assertEquals(66, s.maxSurfaceY);
        assertEquals(1, s.skipCounts.get(TerrainSampler.SkipReason.LIQUID));
        assertEquals(1, s.skipCounts.get(TerrainSampler.SkipReason.TILE_ENTITY));
        assertEquals(1, s.skipCounts.get(TerrainSampler.SkipReason.UNBREAKABLE));
        assertEquals(1, s.skipCounts.get(TerrainSampler.SkipReason.PROTECTED));
        assertEquals(1, s.skipCounts.get(TerrainSampler.SkipReason.PLAYER));
        assertEquals(1, s.skipCounts.get(TerrainSampler.SkipReason.NO_SURFACE));
        assertEquals("62..66", s.heightRangeText());

        TerrainSampler.Column coverColumn = null;
        for (TerrainSampler.Column c : s.validColumns) {
            if (c.x == 1 && c.z == 0) coverColumn = c;
        }
        assertNotNull(coverColumn);
        assertEquals(64, coverColumn.surfaceY);
        assertEquals(1, coverColumn.coverYs.length);
        assertEquals(65, coverColumn.coverYs[0]);
    }

    @Test
    void autoPlanUsesModeAndBuildsCutFillAndSkipLists() {
        FlattenPlanner.Plan plan = FlattenPlanner.plan(unevenWorld(), unevenBox(), null, null,
                stock(COBBLE, 5, DIRT, 0, STONE, 0));
        assertEquals(64, plan.y0);
        assertTrue(plan.autoY);
        assertTrue(plan.needsWork());
        assertFalse(plan.isFlat());

        assertEquals(3, plan.cutCount());
        assertEquals(List.of(
                new BlockPos3(0, 66, 0),
                new BlockPos3(0, 65, 0),
                new BlockPos3(1, 65, 0)), plan.cut);

        assertEquals(2, plan.fillCount());
        assertEquals(List.of(new BlockPos3(2, 63, 0), new BlockPos3(2, 64, 0)), plan.fill);

        assertEquals(6, plan.skippedCount());
        assertEquals(15, plan.totalColumns);
        assertEquals(9, plan.validColumnCount);
        assertEquals(1, plan.skipCounts.get(TerrainSampler.SkipReason.LIQUID));
        assertEquals(1, plan.skipCounts.get(TerrainSampler.SkipReason.TILE_ENTITY));
        assertEquals(1, plan.skipCounts.get(TerrainSampler.SkipReason.PROTECTED));
        assertEquals(1, plan.skipCounts.get(TerrainSampler.SkipReason.PLAYER));
        assertEquals(1, plan.skipCounts.get(TerrainSampler.SkipReason.NO_SURFACE));
        assertEquals(1, plan.skipCounts.get(TerrainSampler.SkipReason.UNBREAKABLE));
        assertTrue(plan.skipSummary().contains("液体"));
        assertTrue(plan.summary().contains("y=64"));

        assertEquals(COBBLE, plan.fillItem);
        assertFalse(plan.fillItemExplicit);
        assertEquals(5, plan.fillAvailable);
        assertTrue(plan.fillEnough());
        assertEquals(5, plan.fillStock.get(COBBLE));
        assertTrue(plan.warnings.isEmpty(), "无异常时不应有警告: " + plan.warnings);
        // 挖/填位置互不重叠（覆盖物清理列不在填充范围内）
        for (BlockPos3 p : plan.cut) assertFalse(plan.fill.contains(p));
    }

    @Test
    void applyingPlanThenReplanningVerifiesFlat() {
        TestBuildWorld world = unevenWorld();
        FlattenPlanner.Plan plan = FlattenPlanner.plan(world, unevenBox(), null, null,
                stock(COBBLE, 10));
        for (BlockPos3 p : plan.cut) world.remove(p.x, p.y, p.z);
        for (BlockPos3 p : plan.fill) world.solid(p.x, p.y, p.z);

        FlattenPlanner.Plan verify = FlattenPlanner.plan(world, unevenBox(), plan.y0, null,
                stock(COBBLE, 5));
        assertEquals(64, verify.y0);
        assertFalse(verify.autoY);
        assertTrue(verify.isFlat(), "应用整平计划后按 y0 重新规划应无需任何工作: " + verify.summary());
        assertEquals(0, verify.cutCount());
        assertEquals(0, verify.fillCount());
        // 跳过列保持不变
        assertEquals(6, verify.skippedCount());
        assertEquals(9, verify.validColumnCount);
        assertEquals(1, verify.skipCounts.get(TerrainSampler.SkipReason.LIQUID));
    }

    @Test
    void explicitTargetYChangesCutFillButIsRecorded() {
        TestBuildWorld world = unevenWorld();
        FlattenPlanner.Plan plan = FlattenPlanner.plan(world, unevenBox(), 65, null, stock(COBBLE, 50));
        assertEquals(65, plan.y0);
        assertFalse(plan.autoY);
        assertEquals(2, plan.cutCount());
        assertTrue(plan.cut.contains(new BlockPos3(0, 66, 0)));
        assertTrue(plan.cut.contains(new BlockPos3(1, 65, 0)), "地表 64 的列：65 上的草也要清掉");
        assertTrue(plan.fill.contains(new BlockPos3(1, 65, 0)), "清掉草后同一格要填到 y0=65");
        assertTrue(plan.fill.contains(new BlockPos3(2, 63, 0)));
        assertTrue(plan.fill.contains(new BlockPos3(2, 64, 0)));
        assertTrue(plan.fill.contains(new BlockPos3(2, 65, 0)));
        assertTrue(plan.fill.contains(new BlockPos3(4, 65, 1)));
        assertEquals(10, plan.fillCount());
        assertTrue(plan.warnings.isEmpty());

        // 指定高度超范围时夹到选区内并给出警告
        FlattenPlanner.Plan clamped = FlattenPlanner.plan(world, unevenBox(), 999, null, stock());
        assertEquals(70, clamped.y0);
        assertTrue(clamped.warnings.stream().anyMatch(w -> w.contains("参考高度")));
    }

    @Test
    void noHeadroomAboveY0ProducesWarningButStillFlatWhenAlreadyLevel() {
        TestBuildWorld world = new TestBuildWorld().floor(0, 3, 0, 2, 64);
        AreaBox box = new AreaBox(0, 60, 0, 3, 64, 2);
        FlattenPlanner.Plan plan = FlattenPlanner.plan(world, box, null, null, stock());
        assertEquals(64, plan.y0);
        assertTrue(plan.isFlat(), "全平且不需挖填");
        assertTrue(plan.warnings.stream().anyMatch(w -> w.contains("没有放置空间")),
                "y0+1 在选区外必须提示: " + plan.warnings);
    }

    @Test
    void unsafeBlocksInsideCutRangeSkipWholeColumn() {
        TestBuildWorld world = new TestBuildWorld();
        // (0,0): 地表 66，但 65 是箱子 → 挖 65..66 会动到 TE → 整列跳过
        world.solid(0, 64, 0).chest(0, 65, 0).solid(0, 66, 0);
        // (1,0): 地表 66，但 65 是基岩 → 整列跳过
        world.solid(1, 64, 0).bedrock(1, 65, 0).solid(1, 66, 0);
        AreaBox box = new AreaBox(0, 60, 0, 1, 70, 0);
        FlattenPlanner.Plan plan = FlattenPlanner.plan(world, box, 64, null, stock());
        assertEquals(0, plan.validColumnCount);
        assertEquals(2, plan.skippedCount());
        assertEquals(0, plan.cutCount());
        assertEquals(0, plan.fillCount());
        assertTrue(plan.isFlat());
        assertEquals(1, plan.skipCounts.get(TerrainSampler.SkipReason.TILE_ENTITY));
        assertEquals(1, plan.skipCounts.get(TerrainSampler.SkipReason.UNBREAKABLE));
        assertTrue(plan.sample.validCount() == 2, "采样阶段视其为有效地表；规划阶段因挖穿不安全再跳过");
    }

    @Test
    void fillMaterialPicksFirstDefaultWithEnoughStockAndRespectsExplicitChoice() {
        TestBuildWorld world = new TestBuildWorld();
        world.solid(0, 64, 0).solid(1, 64, 0).solid(2, 62, 0);
        AreaBox box = new AreaBox(0, 60, 0, 2, 70, 0);

        FlattenPlanner.Plan dirtPlan = FlattenPlanner.plan(world, box, 64, null,
                stock(COBBLE, 1, DIRT, 5, STONE, 0));
        assertEquals(2, dirtPlan.fillCount());
        assertEquals(DIRT, dirtPlan.fillItem);
        assertEquals(5, dirtPlan.fillAvailable);
        assertTrue(dirtPlan.fillEnough());
        assertEquals(1, dirtPlan.fillStock.get(COBBLE));
        assertEquals(5, dirtPlan.fillStock.get(DIRT));

        FlattenPlanner.Plan stonePlan = FlattenPlanner.plan(world, box, 64, "minecraft:stone",
                stock(COBBLE, 1, DIRT, 5, STONE, 3));
        assertEquals(STONE, stonePlan.fillItem);
        assertTrue(stonePlan.fillItemExplicit);
        assertEquals(3, stonePlan.fillAvailable);
        assertTrue(stonePlan.fillEnough());

        FlattenPlanner.Plan shortPlan = FlattenPlanner.plan(world, box, 64, "minecraft:stone",
                stock(COBBLE, 1, DIRT, 5, STONE, 0));
        assertEquals(STONE, shortPlan.fillItem);
        assertFalse(shortPlan.fillEnough());
        assertTrue(shortPlan.warnings.stream().anyMatch(w -> w.contains("填充材料不足")),
                "填材不足必须有明确警告: " + shortPlan.warnings);

        FlattenPlanner.Plan unknown = FlattenPlanner.plan(world, box, 64, "mod:not_a_fill_item",
                stock(DIRT, 9));
        assertEquals(DIRT, unknown.fillItem, "无法识别的指定材料回退自动选择");
        assertFalse(unknown.fillItemExplicit);
        assertTrue(unknown.warnings.stream().anyMatch(w -> w.contains("无法识别")));
    }

    @Test
    void availableSumsMatchingStockEntries() {
        Map<ItemKey, Integer> stock = new LinkedHashMap<>();
        stock.put(COBBLE, 3);
        stock.put(ItemKey.of("minecraft:cobblestone", ItemKey.WILDCARD_META, "Cobble wildcard meta"), 4);
        stock.put(DIRT, 2);
        stock.put(ItemKey.of("minecraft:cobblestone", 1, "Other meta"), 100);
        assertEquals(7, FlattenPlanner.available(stock, COBBLE), "精确键 + 通配 meta 键都算可用；其它 meta 不算");
        assertEquals(2, FlattenPlanner.available(stock, DIRT));
        assertEquals(0, FlattenPlanner.available(stock, STONE));
        assertEquals(0, FlattenPlanner.available(null, COBBLE));
        assertEquals(0, FlattenPlanner.available(stock, null));
    }

    @Test
    void emptyOrUnloadedAreaReportsSkipsInsteadOfFakeFlatWork() {
        AreaBox one = new AreaBox(0, 60, 0, 0, 70, 0);
        TerrainSampler.Sample empty = TerrainSampler.sample(new TestBuildWorld(), one);
        assertEquals(1, empty.skippedCount());
        assertEquals(1, empty.skipCounts.get(TerrainSampler.SkipReason.NO_SURFACE));
        assertEquals(Integer.MIN_VALUE, empty.modeSurfaceY);
        assertEquals("--", empty.heightRangeText());

        TestBuildWorld unloaded = new TestBuildWorld().loaded(false);
        TerrainSampler.Sample u = TerrainSampler.sample(unloaded, new AreaBox(0, 60, 0, 1, 70, 0));
        assertEquals(2, u.skippedCount());
        assertEquals(2, u.skipCounts.get(TerrainSampler.SkipReason.UNLOADED));

        FlattenPlanner.Plan plan = FlattenPlanner.plan(new TestBuildWorld(), one, null, null, stock());
        assertEquals(0, plan.validColumnCount);
        assertEquals(1, plan.skippedCount());
        assertTrue(plan.isFlat());
        assertTrue(plan.warnings.stream().anyMatch(w -> w.contains("没有有效地表列")));
    }

    @Test
    void coverAboveLevelSurfaceIsClearedAndReplanIsFlat() {
        TestBuildWorld world = new TestBuildWorld();
        world.solid(0, 64, 0).cover(0, 65, 0).cover(0, 66, 0);
        AreaBox box = new AreaBox(0, 60, 0, 0, 70, 0);
        FlattenPlanner.Plan plan = FlattenPlanner.plan(world, box, null, null, stock());
        assertEquals(64, plan.y0);
        assertEquals(List.of(new BlockPos3(0, 66, 0), new BlockPos3(0, 65, 0)), plan.cut);
        assertEquals(0, plan.fillCount());
        for (BlockPos3 p : plan.cut) world.remove(p.x, p.y, p.z);
        assertTrue(FlattenPlanner.plan(world, box, 64, null, stock()).isFlat());
    }

    @Test
    void playerInColumnSkipsEvenWhenSurfaceIsFlat() {
        TestBuildWorld world = new TestBuildWorld().floor(0, 1, 0, 0, 64);
        world.player(1, 65, 0);
        TerrainSampler.Sample s = TerrainSampler.sample(world, new AreaBox(0, 60, 0, 1, 70, 0));
        assertEquals(1, s.validCount());
        assertEquals(1, s.skippedCount());
        assertEquals(1, s.skipCounts.get(TerrainSampler.SkipReason.PLAYER));
        assertEquals(0, s.validColumns.get(0).x);
    }
}
