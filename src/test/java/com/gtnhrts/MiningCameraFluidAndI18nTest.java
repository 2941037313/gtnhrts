package com.gtnhrts;

import com.gtnhrts.api.ui.AiProviderPreset;
import com.gtnhrts.api.ui.UiActionResult;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.features.mining.automation.OreMiningController;
import com.gtnhrts.navigation.api.Goal;
import com.gtnhrts.navigation.pathing.AStarPathFinder;
import com.gtnhrts.navigation.pathing.ActionCosts;
import com.gtnhrts.navigation.pathing.IWorldView;
import com.gtnhrts.navigation.pathing.MobilityMath;
import com.gtnhrts.navigation.pathing.MoveType;
import com.gtnhrts.navigation.pathing.PathResult;
import com.gtnhrts.production.recipe.IRecipeSource;
import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.ProductionPlanner;
import com.gtnhrts.production.recipe.ProductionQueue;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.ui.island.RtsDynamicIsland;
import com.gtnhrts.ui.screen.Builder3DHud;
import com.gtnhrts.ui.screen.LiquidCommanderScreen;
import com.gtnhrts.ui.screen.LiquidOverlays;
import com.gtnhrts.ui.screen.LiquidWidgets;
import com.gtnhrts.ui.theme.RtsTheme;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationType;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 覆盖以下核心机制的纯 Java 无头 JUnit 5 回归测试套件：
 * <ul>
 *   <li>深层矿脉岩石阶梯下行挖掘与避开地表水域的干岸竖井入口选址（{@link OreMiningController.ShaftEntryPolicy}、{@link AStarPathFinder}）；</li>
 *   <li>正北方向（&plusmn;180&deg;）连续偏航角解缠绕与脚下前瞻视角防抖稳定器（{@link MobilityMath}）；</li>
 *   <li>流体 1000 mB 计量单位、百万 mB 队列上限以及单桶跨波次循环打水复用（{@link LiquidOverlays.QuantityMath}、{@link ProductionPlanner}）；</li>
 *   <li>客户端中文（{@code zh_*}）与英文（{@code en_US}）实时无感热切换（{@link RtsI18n}）。</li>
 * </ul>
 *
 * <p>严格零 Minecraft 或 LWJGL 类导入依赖。</p>
 */
class MiningCameraFluidAndI18nTest {

    @Test
    void shaftEntryPolicyAndAStarRockStaircaseDescendCleanlyAroundWater() {
        // 1. 矿脉中心 (0, 0) 上方覆盖着 |x| <= 5 && |z| <= 5 的湖泊；干燥河岸从 |x| >= 6 || |z| >= 6 处开始。
        //    3x3 干燥竖井井口中心距水岸边界 5 至少需要达到坐标 >= 7。
        OreMiningController.ShaftEntryPolicy.TerrainProbe lakeProbe = new OreMiningController.ShaftEntryPolicy.TerrainProbe() {
            @Override
            public boolean isColumnLoaded(int x, int z) {
                return Math.abs(x) <= 64 && Math.abs(z) <= 64;
            }

            @Override
            public boolean columnHasSurfaceLiquid(int x, int z, int minCheckY) {
                return Math.abs(x) <= 5 && Math.abs(z) <= 5;
            }

            @Override
            public int findDrySurfaceFeetY(int x, int z) {
                return (Math.abs(x) <= 5 && Math.abs(z) <= 5) ? -1 : 64;
            }

            @Override
            public int findLowestLiquidY(int x, int z, int minY) {
                return (Math.abs(x) <= 5 && Math.abs(z) <= 5) ? 59 : -1;
            }
        };

        BlockPos3 playerOnEastShore = new BlockPos3(12, 64, 0);
        BlockPos3 dryEntry = OreMiningController.ShaftEntryPolicy.findDryShaftEntry(0, 0, 20, playerOnEastShore, lakeProbe);
        assertNotNull(dryEntry, "Must find a dry 3x3 shore entry around surface lake");
        assertTrue(Math.abs(dryEntry.x) >= 7 || Math.abs(dryEntry.z) >= 7,
                "3x3 dry patch center must stay completely outside |x|<=5, |z|<=5 water: got " + dryEntry);
        assertTrue(dryEntry.x > 0, "Dry shaft entry should bias toward player's shore side (+X): got " + dryEntry);
        assertEquals(64, dryEntry.y);

        // 2. 海床安全厚度裕量（至少位于最底层上覆水体下方 5 格）与每次 8 格分段阶梯下探
        assertEquals(54, OreMiningController.ShaftEntryPolicy.computeSafeApproachY(58, 59),
                "Shallow underwater vein (y=58 under riverbed y=59) must descend safely to y=54 before tunneling under water");
        assertEquals(26, OreMiningController.ShaftEntryPolicy.computeSafeApproachY(26, 59),
                "Deep vein (y=26 under y=59 water) keeps its true deep Y");
        assertEquals(56, OreMiningController.ShaftEntryPolicy.computeNextDescentStepY(64, 26));
        assertEquals(48, OreMiningController.ShaftEntryPolicy.computeNextDescentStepY(56, 26));
        assertEquals(26, OreMiningController.ShaftEntryPolicy.computeNextDescentStepY(32, 26));

        OreMiningController.GoalDescendShaft shaftGoal = new OreMiningController.GoalDescendShaft(56, 10, 0, 24);
        assertFalse(shaftGoal.isInGoal(10, 60, 0));
        assertTrue(shaftGoal.isInGoal(18, 56, -6), "Direction-agnostic shaft goal accepts any dry staircase reaching targetY");

        // 3. 开启 allowBreak=true 穿透实心岩石的真实 A* 阶梯式下行寻路（破石代价 = 14 tick/格）
        IWorldView solidStoneWorld = new IWorldView() {
            @Override public boolean isLoaded(int x, int z) { return Math.abs(x) <= 48 && Math.abs(z) <= 48; }
            @Override public boolean canWalkOn(int x, int y, int z) { return y >= 1 && y <= 62; }
            @Override public boolean canWalkThrough(int x, int y, int z) { return y >= 63; }
            @Override public boolean isWater(int x, int y, int z) { return false; }
            @Override public boolean isClimbable(int x, int y, int z) { return false; }
            @Override public boolean isDoorOrGate(int x, int y, int z) { return false; }
            @Override public boolean isDangerous(int x, int y, int z) { return false; }
            @Override public boolean isFallingBlock(int x, int y, int z) { return false; }
            @Override public double getBreakCostTicks(int x, int y, int z) {
                if (y <= 1) return ActionCosts.COST_INF;
                return y <= 62 ? 14.0D : 0.0D;
            }
            @Override public boolean canPlaceAt(int x, int y, int z) { return false; }
            @Override public boolean allowBreak() { return true; }
            @Override public boolean allowPlace() { return false; }
            @Override public boolean allowSprint() { return true; }
            @Override public int maxFallHeight() { return 3; }
            @Override public double placeBlockPenalty() { return 20.0D; }
        };

        BlockPos3 buriedOre = new BlockPos3(6, 50, 0);
        Goal mineGoal = OreMiningController.MinerScoringPolicy.createTightMineGoal(buriedOre);
        AStarPathFinder finder = new AStarPathFinder(new BlockPos3(0, 63, 0), mineGoal, solidStoneWorld);
        Optional<PathResult> pathOpt = finder.calculate(3000L, 4000L);
        assertTrue(pathOpt.isPresent(), "A* with allowBreak=true must carve a downward staircase instead of stalling at surface");
        BlockPos3 end = pathOpt.get().dest();
        assertTrue(mineGoal.isInGoal(end.x, end.y, end.z),
                "A* staircase must reach tight mining adjacency to buried ore " + buriedOre + ", ended at " + end);

        AStarPathFinder shaftFinder = new AStarPathFinder(new BlockPos3(10, 63, 0), shaftGoal, solidStoneWorld);
        Optional<PathResult> shaftPathOpt = shaftFinder.calculate(3000L, 4000L);
        assertTrue(shaftPathOpt.isPresent(), "GoalDescendShaft must solve a walkable rock staircase");
        assertTrue(shaftGoal.isInGoal(shaftPathOpt.get().dest().x, shaftPathOpt.get().dest().y, shaftPathOpt.get().dest().z));
        assertFalse(shaftPathOpt.get().moves.contains(MoveType.DOWNWARD),
                "Open underground rock descent must prefer walkable DESCEND_* staircases over 1x1 vertical pits");
    }

    @Test
    void cameraSmoothingUnwrapsNorthBoundaryAndStabilizesUnderfootNodes() {
        // 1. 跨越正北方向（+179.6 -> -179.6）时平滑解缠绕为 +180.4（仅偏转 +0.8 度，杜绝 -359.2 度原地大甩头！）
        float unwrapped = MobilityMath.unwrapYawRelativeTo(179.6F, -179.6F);
        assertEquals(180.4F, unwrapped, 1.0E-3F);
        assertTrue(Math.abs(unwrapped - 179.6F) < 1.0F);

        float unwrappedReverse = MobilityMath.unwrapYawRelativeTo(-179.5F, 179.5F);
        assertEquals(-180.5F, unwrappedReverse, 1.0E-3F);

        // 多圈连续旋转下的角度连续性校验
        float multiRev = MobilityMath.unwrapYawRelativeTo(539.5F, -179.5F);
        assertEquals(540.5F, multiRev, 1.0E-3F);

        // 2. 死区滤波抑制亚度级微小抖动；maxStep 限制突发性 90 度猛甩视角
        assertEquals(10.0F, MobilityMath.smoothWalkAngleStep(10.0F, 10.4F, 0.24F, 13.5F, 0.65F), 1.0E-5F);
        float stepped = MobilityMath.smoothWalkAngleStep(0.0F, 90.0F, 0.24F, 13.5F, 0.65F);
        assertTrue(stepped > 0.0F && stepped <= 13.5F + 1.0E-4F, "Single-tick visual turn must be capped at 13.5 deg: " + stepped);

        // 3. 沿阶梯/对角走廊的多节点前瞻平滑使视角稳定保持在东南方向 -45 度附近
        PathResult diagPath = new PathResult(
                Arrays.asList(
                        new BlockPos3(0, 64, 0),
                        new BlockPos3(1, 64, 0),
                        new BlockPos3(1, 64, 1),
                        new BlockPos3(2, 64, 1),
                        new BlockPos3(2, 64, 2),
                        new BlockPos3(3, 64, 2)),
                Collections.<MoveType>emptyList(),
                null,
                true,
                6,
                1L);
        float[] lookA = MobilityMath.computeSmoothVisualLookAhead(diagPath, 0, 0.88D, 64.0D, 0.12D);
        float[] lookB = MobilityMath.computeSmoothVisualLookAhead(diagPath, 1, 1.12D, 64.0D, 0.88D);
        assertTrue(lookA[0] >= -65.0F && lookA[0] <= -20.0F, "Look-ahead yaw should track SE corridor, got " + lookA[0]);
        assertTrue(Math.abs(lookA[0] - lookB[0]) < 18.0F,
                "Look-ahead yaw should not whip 90 deg across zig-zag sub-steps: " + lookA[0] + " vs " + lookB[0]);
        assertTrue(Math.abs(lookA[1]) <= 14.0F);
    }

    @Test
    void fluidQuantityUnitsQueueCapAndSingleBucketWaveReuseWorkCleanly() {
        ItemKey oxygenFluid = ItemKey.fluid("oxygen", "Oxygen");
        ItemKey pistonItem = ItemKey.of("minecraft:piston", 0, "Piston");

        // 1. QuantityMath 保持固体物品原有步进逻辑，同时将流体物品单位扩展至 mB（默认 1000，上限 1,000,000）
        assertFalse(LiquidOverlays.QuantityMath.isFluidUnit(pistonItem));
        assertTrue(LiquidOverlays.QuantityMath.isFluidUnit(oxygenFluid));
        assertEquals(1, LiquidOverlays.QuantityMath.parseQuantity(""));
        assertEquals(9999, LiquidOverlays.QuantityMath.parseQuantity("99999"));
        assertEquals(1000, LiquidOverlays.QuantityMath.parseQuantity("", true));
        assertEquals(64000, LiquidOverlays.QuantityMath.parseQuantity("64000", true));
        assertEquals(1_000_000, LiquidOverlays.QuantityMath.parseQuantity("9999999", true));
        assertEquals(1000, LiquidOverlays.QuantityMath.wheelStepDelta(120, false, false, true));
        assertEquals(10000, LiquidOverlays.QuantityMath.wheelStepDelta(120, true, false, true));
        assertEquals(64000, LiquidOverlays.QuantityMath.wheelStepDelta(120, false, true, true));
        assertEquals("16B", LiquidOverlays.QuantityMath.formatPresetChip(16000, true));

        // 2. 无头数量选择器对流体默认初始化为 1000 mB，对固体物品初始化为 1
        LiquidWidgets ui = new LiquidWidgets();
        LiquidOverlays overlays = new LiquidOverlays();
        overlays.openQuantityPickerHeadless(ui, oxygenFluid, null);
        assertEquals("1000", overlays.getQuantityInputValue());
        overlays.openQuantityPickerHeadless(ui, pistonItem, null);
        assertEquals("1", overlays.getQuantityInputValue());

        // 3. ProductionQueue 允许流体排入超过 9999 mB 的任务，同时将固体物品上限维持在 9999
        ProductionQueue.QueueEntry fluidEntry = new ProductionQueue.QueueEntry(oxygenFluid, null, 64000);
        assertEquals(64000, fluidEntry.getCount());
        fluidEntry.adjustCount(16000);
        assertEquals(80000, fluidEntry.getCount());

        ProductionQueue.QueueEntry solidEntry = new ProductionQueue.QueueEntry(pistonItem, null, 50000);
        assertEquals(9999, solidEntry.getCount());

        // 4. 初始 0 个铁桶（仅有 3x 铁锭 + 8x 粘土粉）时的单桶多波次循环复用测试：
        //    规划器必须在第 1 波先造出 1 个铁桶并在全部 8 波次中循环打水复用，而非索要 24 个铁锭造 8 个桶！
        ItemKey ironIngot = ItemKey.of("minecraft:iron_ingot", 0, "Iron Ingot");
        ItemKey emptyBucket = ItemKey.of("minecraft:bucket", 0, "Bucket");
        ItemKey waterBucket = ItemKey.of("minecraft:water_bucket", 0, "Water Bucket");
        ItemKey dryMix = ItemKey.of("gregtech:gt.metaitem.01", 2805, "Concrete Dust");
        ItemKey wetBlock = ItemKey.of("gregtech:gt.blockconcretes", 0, "Wet Concrete");

        RecipeStep craftBucket = new RecipeStep(
                "craft:bucket", RecipeStep.Kind.CRAFTING_3X3, "vanilla:crafting_table",
                0, -1, 0,
                Collections.singletonList(IngredientSpec.consumed(ironIngot, 3)),
                null, false, emptyBucket, 1, Collections.emptyList());
        RecipeStep fillWater = new RecipeStep(
                "water_fill:vanilla_bucket", RecipeStep.Kind.WATER_FILL, "gtnhrts:water_source",
                0, -1, 10,
                Collections.singletonList(IngredientSpec.consumed(emptyBucket, 1)),
                null, false, waterBucket, 1, Collections.emptyList());
        RecipeStep craftWetConcrete = new RecipeStep(
                "craft:wet_concrete", RecipeStep.Kind.CRAFTING_3X3, "vanilla:crafting_table",
                0, -1, 0,
                Arrays.asList(IngredientSpec.consumed(waterBucket, 1), IngredientSpec.consumed(dryMix, 1)),
                null, false, wetBlock, 1,
                Collections.singletonList(new RecipeStep.ItemAmount(emptyBucket, 1)));

        IRecipeSource src = new IRecipeSource() {
            @Override
            public List<RecipeStep> findRecipesProducing(ItemKey target) {
                if (emptyBucket.equals(target)) return Collections.singletonList(craftBucket);
                if (waterBucket.equals(target)) return Collections.singletonList(fillWater);
                if (wetBlock.equals(target)) return Collections.singletonList(craftWetConcrete);
                return Collections.emptyList();
            }
        };

        Map<ItemKey, Integer> stock = new LinkedHashMap<>();
        stock.put(ironIngot, 3); // 铁锭数量恰好仅够合成 1 个铁桶！
        stock.put(dryMix, 8);

        List<WorldStation> stations = Arrays.asList(
                WorldStation.craftingStation(new BlockPos3(1, 64, 0), "Crafting Table"),
                new WorldStation(new BlockPos3(3, 63, 0), StationType.WATER_SOURCE, "gtnhrts:water_source", "Water Pool", 0, -1, -1));

        ProductionPlan plan = ProductionPlanner.plan(
                wetBlock, 8, true, stock, stations, src, Collections.emptyMap(), null);
        assertNotNull(plan);
        assertTrue(plan.success, "Planner must craft 1 bucket from 3 iron ingots and loop 8 waves: " + plan.summary);
        int bucketCrafts = 0;
        int waterScoops = 0;
        for (ProductionPlan.PlannedStage st : plan.stages) {
            if ("craft:bucket".equals(st.recipe.recipeId)) bucketCrafts += st.batches;
            if ("water_fill:vanilla_bucket".equals(st.recipe.recipeId)) waterScoops += st.batches;
        }
        assertEquals(1, bucketCrafts, "Must craft exactly 1 bucket across all 8 waves");
        assertEquals(8, waterScoops, "Must scoop water 8 times reusing that 1 bucket");
    }

    @Test
    void dynamicChineseAndEnglishUiLocalizationSwitchesLiveWithoutRestart() {
        try {
            RtsI18n.setLanguageOverrideForTest("en_US");
            assertFalse(RtsI18n.isChinese());
            for (LiquidCommanderScreen.Route route : LiquidCommanderScreen.Route.values()) {
                String lbl = route.label();
                assertNotNull(lbl);
                assertFalse(lbl.isEmpty());
                assertFalse(containsCjk(lbl), "Route label under en_US must be pure English: " + route + " -> " + lbl);
            }
            for (Builder3DHud.Tool tool : Builder3DHud.Tool.values()) {
                String t = tool.title();
                assertFalse(containsCjk(t), "Builder3DHud Tool title under en_US must be pure English: " + t);
            }
            assertFalse(containsCjk(RtsTheme.active().name()));
            assertFalse(containsCjk(RtsDynamicIsland.styleName(RtsDynamicIsland.STYLE_LIQUID_GLASS)));
            assertFalse(containsCjk(AiProviderPreset.SILICONFLOW.displayName()));
            assertFalse(containsCjk(UiActionResult.notInWorld().message));

            // 免重启实时热切换至简体中文 zh_CN
            RtsI18n.setLanguageOverrideForTest("zh_CN");
            assertTrue(RtsI18n.isChinese());
            assertTrue(containsCjk(LiquidCommanderScreen.Route.HOME.label()));
            assertTrue(containsCjk(Builder3DHud.Tool.SINGLE.title()));
            assertTrue(containsCjk(AiProviderPreset.SILICONFLOW.displayName()));
            assertTrue(containsCjk(RtsDynamicIsland.styleName(RtsDynamicIsland.STYLE_LIQUID_GLASS)));
            assertTrue(containsCjk(UiActionResult.notInWorld().message));
        } finally {
            RtsI18n.setLanguageOverrideForTest(null);
        }
    }

    private static boolean containsCjk(String s) {
        if (s == null) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= '\u4E00' && c <= '\u9FFF') {
                return true;
            }
        }
        return false;
    }
}
